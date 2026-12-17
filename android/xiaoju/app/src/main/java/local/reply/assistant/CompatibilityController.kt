package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import okhttp3.Call
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/** User-initiated captures, with optional review shortcut for measured WeChat / QQ crops. */
class CompatibilityController(
    private val service: AccessibilityService,
    private val settings: AppSettings,
    private val overlay: ReplyOverlay,
    private val main: Handler,
    private val worker: ExecutorService,
    private val writeClipboard: (ReplySuggestion) -> Unit
) {
    private data class Window(val id: Int, val bounds: Box, val keyboardTop: Int?, val app: ChatApp, val scene: DetectedChat?)
    private data class Snapshot(val window: Window, val epoch: Long, val jpeg: ByteArray)
    private val gate = RequestGate()
    private var epoch = 0L
    private var image: Bitmap? = null
    private var previewWindow: Window? = null
    private var previewEpoch = 0L
    private var snapshot: Snapshot? = null
    private var suggestions = emptyList<ReplySuggestion>()
    private var refinement = ""
    private var promptOwner: Window? = null
    private val presence = ChatPresence()
    private var entryWindow: Window? = null
    private val conversation = ConversationWatch()
    private var contentChanged = false
    var identityUncertain = false; private set
    private val inspector = ChatWindowInspector(service)
    private val inputBridge = ChatInputBridge(service)
    private var pendingEdit: InputEdit? = null
    private var activating: Window? = null
    var fillStage = "idle"; private set
    var transitionState = "idle"; private set
    private val vision = LocalWechatVision(service, main, ::refresh)
    private var manualCapture = false
    private var lastManualScreenshotAt = 0L
    @Volatile private var call: Call? = null

    private fun allowed() = settings.enabled && settings.consent && settings.compatibilityMode
    private fun currentWindow(): Window? = currentWindow(requireChat = true)
    private fun currentWindow(requireChat: Boolean, watchContent: Boolean = true): Window? {
        if (!allowed() || !vision.available()) { vision.stop(); return null }
        val windows = service.windows
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val app = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive }
        val chatApp = settings.chatApp(app?.root?.packageName?.toString())
        if (app == null || chatApp == null) { vision.stop(); return null }
        val rect = Rect().also { app.getBoundsInScreen(it) }
        if (rect.width() < 100 || rect.height() < 200) return null
        val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { Rect().also(it::getBoundsInScreen).top }
        val bounds = Box(rect.left, rect.top, rect.right, rect.bottom)
        val visual = settings.autoDetectChats && settings.localWechatVision && settings.localVisionConsent && chatApp == ChatApp.WECHAT
        val scene = if (visual) {
            if (manualCapture) vision.deferCapture(SystemClock.elapsedRealtime() + 600)
            vision.observe(app, bounds, keyboard)
        } else { vision.stop(); if (chatApp != ChatApp.WECHAT) inspector.inspect(app, chatApp, bounds,
            watchContent = watchContent && snapshot != null && suggestions.isNotEmpty()) else null }
        // Without local picture consent WeChat has an explicitly manual entry, while QQ stays automatic.
        if (requireChat && settings.autoDetectChats && (chatApp == ChatApp.QQ || visual) && scene == null) return null
        return Window(app.id, bounds, keyboard, chatApp, scene)
    }
    private fun recognized(window: Window) = window.scene != null || !settings.autoDetectChats ||
        (window.app != ChatApp.QQ && !(window.app == ChatApp.WECHAT && settings.localWechatVision && settings.localVisionConsent))
    private fun contentLayout(window: Window) = "${window.id}:${window.app.packageName}:${window.scene?.contactKey}:${window.bounds}:${window.keyboardTop}:${window.scene?.crop}"
    private fun observeContent(window: Window) {
        if (suggestions.isNotEmpty() && conversation.observe(contentLayout(window), window.scene?.contentKey, window.scene?.sampleId) && !contentChanged) {
            contentChanged = true
            overlay.contextChanged()
        }
    }
    private fun retainUnconfirmed() {
        gate.cancel(); activating = null
        pendingEdit = null
        synchronized(this) { call?.cancel(); call = null }
        identityUncertain = true; contentChanged = true
        overlay.contextChanged(identityChanged = true)
    }
    private fun matches(window: Window): Boolean {
        // Identity checks do not consume body digests; keep fresh structure and title checks.
        val now = currentWindow(requireChat = true, watchContent = false)
        return allowed() && now?.id == window.id && now.bounds == window.bounds && now.app == window.app &&
            now.scene?.contactKey == window.scene?.contactKey
    }
    private fun sameApplication(window: Window): Boolean {
        if (!allowed() || !vision.available()) return false
        val apps = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val active = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: return false
        return active.id == window.id && settings.chatApp(active.root?.packageName?.toString()) == window.app
    }
    fun onEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (settings.chatApp(event.packageName?.toString()) == null) return
        val activeApp = snapshot?.window?.app ?: previewWindow?.app
        if (activeApp != null && event?.packageName?.toString() != activeApp.packageName) return
        if (promptOwner != null) { if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) epoch++; return }
        // Opaque WeChat pages report frequent content events unrelated to a chat change.
        // Keep the reviewed image fixed; window identity is checked separately in refresh().
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        pendingEdit?.let { if (gate.current(it.token) && it.matches(event.windowId, event.packageName?.toString(), event.text)) return }
        epoch++
        if (snapshot != null && suggestions.isNotEmpty()) {
            // Editing a draft does not discard the generated candidates. A write in flight is canceled.
            val writing = gate.busy()
            if (writing) {
                gate.cancel(); activating = null
                pendingEdit = null
                synchronized(this) { call?.cancel(); call = null }
            }
            snapshot = snapshot?.copy(epoch = epoch)
            if (writing) { overlay.replies(suggestions); if (contentChanged) overlay.contextChanged() }
            return
        }
        if (gate.busy() || image != null || snapshot != null) {
            overlay.hidePanel(); release()
            overlay.error("聊天输入发生了变化，请重新截取需要参考的对话。")
        }
    }
    fun refresh() {
        promptOwner?.let { owner ->
            if (!allowed() || !ChatWindowScope.presented(service, owner.id, owner.app.packageName)) { overlay.hideAll(); release() }
            else if (overlay.isEditingPrompt) vision.stop()
            return
        }
        val now = currentWindow(requireChat = false)
        activating?.let { expected ->
            if (!sameApplication(expected)) { overlay.hideAll(); release() }
            else if (now?.scene?.contactKey != null && now.scene.contactKey != expected.scene?.contactKey) {
                if (suggestions.isNotEmpty()) retainUnconfirmed()
                else { overlay.hidePanel(); release(); overlay.error(FailureKind.CHANGED.message) }
            }
            // Focus may resize the window and temporarily invalidate visual recognition.
            // No read/write proceeds until the new layout and contact have been verified.
            return
        }
        if (now == null) {
            val prior = entryWindow
            val focused = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            if (allowed() && vision.available() && prior != null && focused?.id == prior.id && focused.root == null &&
                presence.visible("${prior.app.packageName}:${prior.id}", false, false, SystemClock.elapsedRealtime())) {
                if (!overlay.isPanelVisible) overlay.showBubble()
                return
            }
            entryWindow = null; presence.reset(); overlay.hideAll(); release(); return
        }
        val identified = recognized(now)
        val nonChat = now.app == ChatApp.WECHAT && vision.state == "non_chat"
        val composerOnly = now.app == ChatApp.WECHAT && vision.composerFound && vision.state == "uncertain"
        val entryVisible = presence.visible("${now.app.packageName}:${now.id}", identified || composerOnly, nonChat, SystemClock.elapsedRealtime())
        if (identified || composerOnly) entryWindow = now
        if (!identified) {
            if (nonChat) { entryWindow = null; overlay.hideAll(); release() }
            else if (entryVisible) { if (!overlay.isPanelVisible) overlay.showBubble() }
            else if (suggestions.isEmpty() || !overlay.isPanelVisible) { overlay.hideAll(); release() }
            return
        }
        val previous = snapshot?.window ?: previewWindow
        if (previous != null && (previous.id != now.id || previous.app != now.app ||
                previous.scene?.contactKey != now.scene?.contactKey)) {
            transitionState = "changed;window=" + (previous.id != now.id) + ";app=" + (previous.app != now.app) + ";contact=" + (previous.scene?.contactKey != now.scene?.contactKey)
            if (suggestions.isNotEmpty() && previous.app == now.app) {
                if (!identityUncertain) retainUnconfirmed()
                return
            }
            overlay.hidePanel(); release()
            overlay.error("聊天窗口或联系人已变化，请重新截取对话。")
        } else {
            if (identityUncertain) { identityUncertain = false; overlay.contextReconfirmed() }
            if (previous != null && (previous.bounds != now.bounds || previous.keyboardTop != now.keyboardTop)) {
                if (suggestions.isNotEmpty()) snapshot = snapshot?.copy(window = now)
                else if (previewWindow != null) { overlay.hidePanel(); release(); overlay.error("窗口布局已变化，请重新确认选区。"); return }
            }
            observeContent(now)
            if (!overlay.isPanelVisible) overlay.showBubble()
        }
    }
    fun release() {
        activating = null
        pendingEdit = null
        manualCapture = false
        gate.cancel()
        synchronized(this) { call?.cancel(); call = null }
        image?.recycle(); image = null; previewWindow = null
        snapshot?.jpeg?.fill(0); snapshot = null
        suggestions = emptyList()
        refinement = ""; promptOwner = null
        contentChanged = false; identityUncertain = false; conversation.reset(); overlay.clearNotice()
    }
    fun stopRecognition() { vision.stop() }
    fun close() { release(); vision.close() }
    fun generate() {
        if (gate.busy() || promptOwner != null) return
        val window = if (allowed()) currentWindow() else null
        if (window == null) {
            if (allowed() && currentWindow(requireChat = false) != null) {
                if (suggestions.isNotEmpty()) retainUnconfirmed()
                toast("正在核对当前聊天，请保持该页稍后重试。"); return
            }
            overlay.hideAll(); release(); toast("请打开已添加应用的文字聊天页；暂不支持的页面可在首页选择手动入口。"); return
        }
        val cached = snapshot
        if (cached != null && !contentChanged && matches(cached.window) && cached.epoch == epoch) {
            val token = gate.begin() ?: return
            overlay.loading(); request(token, cached); return
        }
        val background = if (cached?.window?.id == window.id && cached.window.app == window.app &&
            cached.window.scene?.contactKey == window.scene?.contactKey) refinement else ""
        release(); refinement = background
        val captureEpoch = epoch
        val token = gate.begin() ?: return
        overlay.loading()
        if (canSkipReview(window) && window.app == ChatApp.WECHAT) {
            // Recheck on-device after this tap. The recognition frames never enter the upload chain.
            vision.verify(window.scene?.contactKey) { valid ->
                if (!gate.current(token)) return@verify
                val fresh = currentWindow()
                if (!valid || !matches(window) || captureEpoch != epoch || fresh == null) {
                    fail(token, FailureKind.CHANGED)
                } else capture(fresh, captureEpoch, token)
            }
        } else capture(window, captureEpoch, token)
    }
    fun editPrompt() {
        if (gate.busy() || promptOwner != null) return
        val captured = snapshot ?: return
        if (identityUncertain || !matches(captured.window)) { toast("请先重新核对当前会话，再调整方向。"); return }
        promptOwner = captured.window
        try {
            overlay.showPrompt(refinement, { value ->
                val instruction = try { Refinement.validate(value) } catch (failure: ReplyFailure) {
                    promptOwner = null; toast(failure.kind.message); refresh(); return@showPrompt
                }
                val token = gate.begin() ?: run { promptOwner = null; return@showPrompt }
                val started = SystemClock.elapsedRealtime()
                overlay.status("正在核对当前会话…", "基于本次截图和你的补充调整，不会发送聊天消息。")
                main.post(object : Runnable {
                    override fun run() {
                        if (!gate.current(token)) return
                        if (!allowed() || !ChatWindowScope.presented(service, captured.window.id, captured.window.app.packageName)) {
                            overlay.hideAll(); release(); return
                        }
                        val now = currentWindow()
                        if (now?.scene?.contactKey != null && now.scene.contactKey != captured.window.scene?.contactKey) {
                            promptOwner = null; overlay.replies(suggestions); retainUnconfirmed(); return
                        }
                        if (now != null && now.id == captured.window.id && now.app == captured.window.app &&
                            now.scene?.contactKey == captured.window.scene?.contactKey) {
                            promptOwner = null; refinement = instruction
                            val reviewed = captured.copy(window = now, epoch = epoch)
                            snapshot = reviewed
                            overlay.loading(); request(token, reviewed); return
                        }
                        if (SystemClock.elapsedRealtime() - started > 5000) {
                            gate.finish(token); promptOwner = null; overlay.replies(suggestions)
                            retainUnconfirmed(); toast("未能核对会话，调整尚未提交，请稍后重试。"); return
                        }
                        main.postDelayed(this, 80)
                    }
                })
            }, { settleCanceledPrompt(captured.window) })
        } catch (_: Exception) { promptOwner = null; toast("无法打开方向输入框，请稍后重试。"); refresh() }
    }
    private fun settleCanceledPrompt(owner: Window) {
        val started = SystemClock.elapsedRealtime()
        main.post(object : Runnable {
            override fun run() {
                if (promptOwner !== owner) return
                if (!allowed() || !ChatWindowScope.presented(service, owner.id, owner.app.packageName)) {
                    overlay.hideAll(); release(); return
                }
                val now = currentWindow()
                if (now != null && now.id == owner.id && now.app == owner.app) {
                    promptOwner = null
                    if (now.scene?.contactKey != owner.scene?.contactKey) { retainUnconfirmed(); return }
                    snapshot = snapshot?.copy(window = now, epoch = epoch)
                    refresh(); return
                }
                if (SystemClock.elapsedRealtime() - started > 5000) { promptOwner = null; retainUnconfirmed(); return }
                main.postDelayed(this, 80)
            }
        })
    }
    private fun canSkipReview(window: Window) = CropReviewPolicy.canSkip(settings.skipCropConfirmation,
        settings.autoDetectChats, window.app, window.scene, window.bounds, window.keyboardTop)
    private fun capture(window: Window, captureEpoch: Long, token: Long) {
        manualCapture = true
        val delay = (450 - (SystemClock.elapsedRealtime() - maxOf(vision.lastScreenshotAt, lastManualScreenshotAt))).coerceAtLeast(0)
        vision.deferCapture(SystemClock.elapsedRealtime() + delay + 700)
        main.postDelayed({
        if (!gate.current(token)) { manualCapture = false; return@postDelayed }
        if (!matches(window)) { manualCapture = false; fail(token, FailureKind.CHANGED); return@postDelayed }
        lastManualScreenshotAt = SystemClock.elapsedRealtime()
        try {
            service.takeScreenshotOfWindow(window.id, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    manualCapture = false
                    vision.deferCapture(SystemClock.elapsedRealtime() + 450)
                    var bitmap: Bitmap? = null
                    try {
                        if (!gate.current(token)) return
                        if (!matches(window) || captureEpoch != epoch) { fail(token, FailureKind.CHANGED); return }
                        val wrapped = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            ?: throw ReplyFailure(FailureKind.CAPTURE)
                        bitmap = try { wrapped.copy(Bitmap.Config.ARGB_8888, false) } finally { wrapped.recycle() }
                            ?: throw ReplyFailure(FailureKind.CAPTURE)
                        val owned = bitmap
                        val measured = window.scene?.crop?.takeIf { window.bounds.contains(it) && it.width >= 100 && it.height >= 100 }
                            ?.let { CompatibilityCrop.fromWindow(owned.width, owned.height, window.bounds, it) }
                            ?.takeIf { Box(0, 0, owned.width, owned.height).contains(it) && it.width >= 100 && it.height >= 100 }
                        val selection = measured
                            ?: CompatibilityCrop.initial(owned.width, owned.height, window.bounds,
                                service.resources.displayMetrics.density, window.keyboardTop)
                        if (measured != null && settings.configured && canSkipReview(window) && currentWindow()?.keyboardTop == window.keyboardTop) {
                            bitmap = null
                            submit(owned, window, captureEpoch, selection, token)
                            return
                        }
                        if (!gate.finish(token)) return
                        image = owned; previewWindow = window; previewEpoch = captureEpoch; bitmap = null
                        overlay.preview(owned, selection, ::confirm) {
                            overlay.hideAll(); release()
                            service.startActivity(Intent(service, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    } catch (_: Exception) {
                        image?.recycle(); image = null; previewWindow = null
                        if (!gate.finish(token)) gate.cancel()
                        overlay.error(FailureKind.CAPTURE.message)
                    } finally { bitmap?.recycle(); result.hardwareBuffer.close() }
                }
                override fun onFailure(errorCode: Int) { manualCapture = false; fail(token, FailureKind.CAPTURE) }
            })
        } catch (_: Exception) { manualCapture = false; fail(token, FailureKind.CAPTURE) }
        }, delay)
    }
    private fun confirm(selection: Box) {
        if (gate.busy()) return
        val bitmap = image ?: return
        val window = previewWindow ?: return
        if (!matches(window) || previewEpoch != epoch) { overlay.hidePanel(); release(); overlay.error(FailureKind.CHANGED.message); return }
        if (!settings.configured) { toast("请先检查首页的账号与服务连接；当前预览没有上传。"); return }
        val token = gate.begin() ?: return
        overlay.loading()
        image = null; previewWindow = null
        submit(bitmap, window, previewEpoch, selection, token)
    }
    private fun submit(bitmap: Bitmap, window: Window, captureEpoch: Long, selection: Box, token: Long) {
        try {
            if (!gate.current(token)) return
            if (!matches(window) || captureEpoch != epoch) { fail(token, FailureKind.CHANGED); return }
            val jpeg = jpeg(bitmap, selection, window.app.packageName, window.scene?.kind ?: ChatKind.UNKNOWN)
            val captured = Snapshot(window, captureEpoch, jpeg)
            snapshot = captured
            request(token, captured)
        } catch (_: Exception) { fail(token, FailureKind.CAPTURE) }
        finally { bitmap.recycle() }
    }
    private fun jpeg(bitmap: Bitmap, area: Box, packageName: String, kind: ChatKind): ByteArray {
        if (!Box(0, 0, bitmap.width, bitmap.height).contains(area) || area.height < 100 || area.width < 100)
            throw ReplyFailure(FailureKind.CAPTURE)
        val cropped = Bitmap.createBitmap(bitmap, area.left, area.top, area.width, area.height)
        try {
            val scale = minOf(1f, 1600f / maxOf(cropped.width, cropped.height))
            val resized = if (scale < 1f) Bitmap.createScaledBitmap(cropped,
                (cropped.width * scale).roundToInt().coerceAtLeast(1), (cropped.height * scale).roundToInt().coerceAtLeast(1), true) else cropped
            return try {
                val labelled = ReplyImage.label(resized, packageName, kind)
                try { ByteArrayOutputStream().use { stream ->
                    if (!labelled.compress(Bitmap.CompressFormat.JPEG, 82, stream)) throw ReplyFailure(FailureKind.CAPTURE)
                    stream.toByteArray()
                } } finally { if (labelled !== resized) labelled.recycle() }
            } finally { if (resized !== cropped) resized.recycle() }
        } finally { if (cropped !== bitmap) cropped.recycle() }
    }
    private fun request(token: Long, captured: Snapshot) {
        // Only the DUMP-protected debug preview creates an empty image. It must never call a model.
        if (captured.jpeg.isEmpty()) {
            if (gate.finish(token)) { suggestions = Ui.sampleReplies(); overlay.replies(suggestions) }
            return
        }
        val previous = suggestions
        val instruction = refinement
        val started = SystemClock.elapsedRealtime()
        worker.execute {
            try {
                val provider = GenerationProvider(settings)
                val next = provider.newCall(captured.jpeg, previous, captured.window.app.packageName,
                    captured.window.scene?.kind ?: ChatKind.UNKNOWN, instruction, settings.profileForGeneration())
                synchronized(this) {
                    if (!gate.current(token)) { next.cancel(); return@execute }
                    call = next
                }
                val replies = provider.execute(next)
                main.post {
                    if (!gate.current(token)) return@post
                    if (!matches(captured.window) || captured.epoch != epoch) { fail(token, FailureKind.CHANGED); return@post }
                    if (gate.finish(token)) {
                        call = null; suggestions = replies
                        conversation.reset(); observeContent(captured.window)
                        overlay.replies(replies)
                    }
                }
            } catch (error: Exception) {
                val kind = (error as? ReplyFailure)?.kind ?: FailureKind.NETWORK
                Log.i("ReplyAssistant", "compatibility_error=" + kind.name)
                main.post { fail(token, kind) }
            } finally { Log.i("ReplyAssistant", "compatibility_ms=" + (SystemClock.elapsedRealtime() - started)) }
        }
    }
    private fun fail(token: Long, kind: FailureKind) {
        if (!gate.finish(token)) return
        pendingEdit = null
        fillStage = "failed:" + kind.name + ":" + fillStage
        activating = null
        synchronized(this) { call?.cancel(); call = null }
        if (kind == FailureKind.CHANGED && suggestions.isNotEmpty() && snapshot != null &&
            currentWindow(requireChat = false)?.app == snapshot?.window?.app && vision.state != "non_chat") {
            overlay.replies(suggestions); retainUnconfirmed(); return
        }
        if (kind == FailureKind.CHANGED) { snapshot?.jpeg?.fill(0); snapshot = null; suggestions = emptyList() }
        if (kind != FailureKind.CANCELED) overlay.error(kind.message, onKeep = if (snapshot != null && suggestions.isNotEmpty()) {
            { overlay.replies(suggestions); refresh() }
        } else null)
    }
    fun choose(reply: ReplySuggestion) {
        if (promptOwner != null) return
        if (!settings.directFill) { copy(reply); return }
        fill(reply, null)
    }
    private fun fill(reply: ReplySuggestion, approvedDraft: ChatInputBridge.Target?, focusAttempted: Boolean = false) {
        if (gate.busy()) return
        fillStage = "validating"
        val captured = snapshot ?: return
        if (identityUncertain) { toast("当前会话暂未核对，请点“重新生成”后再填入。"); return }
        if (reply !in suggestions || !matches(captured.window) || captured.epoch != epoch) {
            if (reply in suggestions && sameApplication(captured.window)) { retainUnconfirmed(); return }
            overlay.hidePanel(); release(); overlay.error(FailureKind.CHANGED.message); return
        }
        val token = gate.begin() ?: return
        overlay.status("正在核对当前输入框…", "保持当前聊天，填入后由你检查发送。")
        val checked: (Boolean) -> Unit = checked@ { valid ->
            if (!gate.current(token)) return@checked
            if (!valid || !matches(captured.window) || captured.epoch != epoch) {
                fillStage = "fresh_context_rejected"
                if (gate.finish(token)) overlay.copyFallback(reply) { overlay.replies(suggestions) }
                return@checked
            }
            worker.execute {
                fillStage = "reading"
                val target = inputBridge.read(captured.window.id, captured.window.app.packageName)
                main.post read@ {
                    if (!gate.current(token)) return@read
                    if (!matches(captured.window) || captured.epoch != epoch) { fail(token, FailureKind.CHANGED); return@read }
                    if (target == null) {
                        fillStage = "no_editor"
                        val now = currentWindow()
                        if (!focusAttempted && approvedDraft == null && now?.keyboardTop == null && now?.scene?.crop != null &&
                            now.scene.contactKey != null && now.scene.contactKey == captured.window.scene?.contactKey) {
                            activateEditor(token, captured, now, reply)
                            return@read
                        }
                        gate.finish(token); overlay.copyFallback(reply) { overlay.replies(suggestions) }; return@read
                    }
                    if (approvedDraft != null && (!inputBridge.sameEditor(approvedDraft, target) || !InputSafety.unchanged(approvedDraft.text, target.text))) {
                        gate.finish(token); overlay.error("草稿或输入框刚刚发生了变化，已保留原内容，请重新选择。"); return@read
                    }
                    if (target.text.isNotEmpty() && approvedDraft == null) {
                        gate.finish(token)
                        overlay.confirmDraft({ fill(reply, target) }, { overlay.replies(suggestions) })
                        return@read
                    }
                    fillStage = "writing"
                    val insertion = InputSafety.insertion(reply.text)
                    pendingEdit = InputEdit(token, target.windowId, target.pkg, insertion)
                    worker.execute {
                        val replaced = inputBridge.replace(target, insertion) {
                            gate.current(token) && (captured.window.scene?.method != "local_vision" || vision.recent(captured.window.scene.contactKey))
                        }
                        main.postDelayed({
                            fillStage = "write_result:" + replaced
                            if (!gate.current(token)) return@postDelayed
                            worker.execute {
                                val fresh = if (replaced) inputBridge.read(target.windowId, target.pkg, target) else null
                                main.post verified@ {
                                    if (!gate.current(token)) return@verified
                                    if (!matches(captured.window)) {
                                        val now = currentWindow()
                                        fillStage = "result_context;present=" + (now != null) + ";same_id=" + (now?.id == captured.window.id) + ";same_bounds=" + (now?.bounds == captured.window.bounds) + ";same_contact=" + (now?.scene?.contactKey == captured.window.scene?.contactKey)
                                        fail(token, FailureKind.CHANGED); return@verified
                                    }
                                    if (gate.finish(token)) {
                                        pendingEdit = null
                                        if (fresh != null && InputSafety.verified(insertion, fresh.text)) {
                                            fillStage = "verified"
                                            overlay.hideAll(); release(); refresh(); toast("已填入，检查后由你发送。")
                                        } else { fillStage = "write_unverified;accepted=" + replaced + ";read_available=" + (fresh != null); overlay.copyFallback(reply) { overlay.replies(suggestions) } }
                                    }
                                }
                            }
                        }, 200)
                    }
                }
            }
        }
        if (captured.window.scene?.method == "local_vision") vision.verify(captured.window.scene.contactKey, checked) else checked(true)
    }
    private fun activateEditor(token: Long, captured: Snapshot, window: Window, reply: ReplySuggestion) {
        val crop = window.scene?.crop ?: return
        val point = if (vision.recent(window.scene.contactKey)) ComposerFocus.point(window.app, window.scene,
            window.bounds, window.keyboardTop, service.resources.displayMetrics.density) else null
        activating = window
        fillStage = "focusing"
        // The bottom panel covers the closed-keyboard composer. Remove it before the focus tap.
        overlay.hidePanel()
        fun fallback(reason: String) {
            if (!gate.finish(token)) return
            activating = null
            fillStage = "focus_unavailable:$reason"
            overlay.copyFallback(reply) { overlay.replies(suggestions) }
        }
        // WindowManager removes the panel's input surface asynchronously. Do not tap through it.
        main.postDelayed({
        if (!gate.current(token)) return@postDelayed
        inputBridge.activate(window.id, window.app.packageName, crop, point, {
            gate.current(token) && matches(window) && captured.epoch == epoch &&
                (window.scene.method != "local_vision" || vision.recent(window.scene.contactKey))
        }) focused@ { accepted ->
            if (!gate.current(token)) return@focused
            if (!accepted) { fallback("action_rejected"); return@focused }
            val started = SystemClock.elapsedRealtime()
            fillStage = "focus_accepted"
            overlay.status("正在唤起聊天输入框…", "需要时会展开键盘，已有草稿会先确认。")
            main.post(object : Runnable {
                override fun run() {
                    if (!gate.current(token)) return
                    if (!sameApplication(window)) {
                        fillStage = "focus_window_changed"
                        fail(token, FailureKind.CHANGED); return
                    }
                    if (captured.epoch != epoch) { fillStage = "focus_epoch_changed"; fail(token, FailureKind.CHANGED); return }
                    val fresh = currentWindow()
                    if (fresh?.scene?.contactKey != null && fresh.scene.contactKey != window.scene.contactKey) {
                        fillStage = "focus_contact_changed"
                        fail(token, FailureKind.CHANGED); return
                    }
                    if (fresh != null && fresh.scene?.contactKey == window.scene.contactKey) {
                        // A visible keyboard can precede QQ's usable input connection. Wait for a
                        // complete readable editor, then let fill() re-read and protect any draft.
                        val poll = this
                        worker.execute {
                            val ready = inputBridge.read(fresh.id, fresh.app.packageName) != null
                            main.post ready@ {
                                if (!gate.current(token)) return@ready
                                if (!sameApplication(window) || captured.epoch != epoch) {
                                    fail(token, FailureKind.CHANGED); return@ready
                                }
                                if (ready) {
                                    if (gate.finish(token)) {
                                        activating = null
                                        snapshot = captured.copy(window = fresh)
                                        // Readiness is not approval to replace a user's draft.
                                        fill(reply, null, focusAttempted = true)
                                    }
                                } else if (SystemClock.elapsedRealtime() - started > 3500) fallback("readiness_timeout")
                                else main.postDelayed(poll, 80)
                            }
                        }
                    } else if (SystemClock.elapsedRealtime() - started > 3500) fallback("readiness_timeout")
                    else main.postDelayed(this, 80)
                }
            })
        }
        }, 120)
    }
    fun copy(reply: ReplySuggestion) {
        if (gate.busy() || promptOwner != null) return
        val captured = snapshot ?: return
        if (identityUncertain) { toast("当前会话暂未核对，请先重新生成。"); return }
        if (reply !in suggestions || !matches(captured.window) || captured.epoch != epoch) {
            if (reply in suggestions && sameApplication(captured.window)) { retainUnconfirmed(); return }
            overlay.hidePanel(); release(); overlay.error(FailureKind.CHANGED.message); return
        }
        writeClipboard(reply)
        overlay.hideAll(); release(); refresh()
    }
    private fun toast(text: String) { Toast.makeText(service, text, Toast.LENGTH_LONG).show() }
}

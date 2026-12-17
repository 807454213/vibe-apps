package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.view.inputmethod.EditorInfo
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import okhttp3.Call
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class ReplyAccessibilityService : AccessibilityService() {
    companion object {
        private var instance = WeakReference<ReplyAccessibilityService>(null)
        fun isConnected(): Boolean = instance.get() != null
        fun refresh() { instance.get()?.let { service -> service.main.post { service.refreshState() } } }
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val gate = RequestGate()
    private lateinit var settings: AppSettings
    private lateinit var bridge: WeChatBridge
    private lateinit var overlay: ReplyOverlay
    private lateinit var compatibility: CompatibilityController
    private var lastCompatibilityMode = true
    @Volatile var inputSession = 0L; private set
    @Volatile var composingActive = false; private set
    @Volatile var inputSelectionStart = -1; private set
    @Volatile var inputSelectionEnd = -1; private set
    private var inputPackage = ""
    private var inputField = 0
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            if (!restarting || attribute.packageName != inputPackage || attribute.fieldId != inputField) inputSession++
            inputPackage = attribute.packageName.orEmpty(); inputField = attribute.fieldId
            inputSelectionStart = attribute.initialSelStart; inputSelectionEnd = attribute.initialSelEnd
            if (!restarting) composingActive = false
        }
        override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
            super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
            composingActive = candidatesStart >= 0 && candidatesEnd > candidatesStart
            inputSelectionStart = newSelStart; inputSelectionEnd = newSelEnd
        }
        override fun onFinishInput() { inputSession++; composingActive = false; inputSelectionStart = -1; inputSelectionEnd = -1; super.onFinishInput() }
    }
    @Volatile private var apiCall: Call? = null
    private var capture: CapturedChat? = null
    private var suggestions = emptyList<ReplySuggestion>()
    private var contentChanged = false
    private var legacyIdentityUncertain = false
    private var legacyRefinement = ""
    private var legacyPromptOwner: CapturedChat? = null
    private var refreshDueAt = 0L
    private val refreshRunnable = Runnable { refreshDueAt = 0L; refreshState() }
    private fun scheduleRefresh(delay: Long) {
        val due = RecognitionTiming.refreshAt(SystemClock.uptimeMillis(), refreshDueAt, delay)
        if (due == refreshDueAt) return
        main.removeCallbacks(refreshRunnable)
        refreshDueAt = due
        main.postAtTime(refreshRunnable, due)
    }
    private val foregroundWatch = object : Runnable {
        override fun run() {
            if (::overlay.isInitialized && allowed() && settings.compatibilityMode) {
                // Some opaque WeChat pages omit the final focus/content event after a transition.
                // QQ uses structural metadata; opted-in WeChat vision is local only.
                clearCache()
                refreshState()
            }
            main.postDelayed(this, 600)
        }
    }
    private data class CapturedChat(val page: ChatPage, val jpeg: ByteArray)

    override fun onServiceConnected() {
        super.onServiceConnected()
        settings = AppSettings(this)
        bridge = WeChatBridge(this)
        overlay = ReplyOverlay(this, settings, ::generate, ::closePanel, ::choose, ::copy, ::pauseByDrag, ::editPrompt)
        compatibility = CompatibilityController(this, settings, overlay, main, worker, ::writeClipboard)
        lastCompatibilityMode = settings.compatibilityMode
        instance = WeakReference(this)
        refreshState()
        main.removeCallbacks(foregroundWatch)
        main.postDelayed(foregroundWatch, 600)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::overlay.isInitialized) return
        if (!allowed()) { scheduleRefresh(0); return }
        if (settings.compatibilityMode) compatibility.onEvent(event)
        val transition = event?.eventType in setOf(AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_VIEW_FOCUSED)
        scheduleRefresh(if (transition) 50 else 220)
    }
    private fun allowed() = settings.enabled && settings.consent
    private fun readPage(includeMessages: Boolean = true): LiveChat? = try {
        if (settings.chatApp(ChatApp.WECHAT.packageName) == null) null else bridge.read(includeMessages)
    } catch (_: Exception) { null }
    private fun refreshState() {
        if (!::overlay.isInitialized) return
        val info = serviceInfo
        val flag = android.accessibilityservice.AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
        val nextFlags = if (allowed() && settings.directFill) info.flags or flag else info.flags and flag.inv()
        if (info.flags != nextFlags) { info.flags = nextFlags; serviceInfo = info }
        overlay.updateKeyboard()
        if (lastCompatibilityMode != settings.compatibilityMode) {
            overlay.hideAll(); release(); compatibility.release(); compatibility.stopRecognition()
            lastCompatibilityMode = settings.compatibilityMode
        }
        if (settings.compatibilityMode) { compatibility.refresh(); return }
        if (!allowed()) { release(); overlay.hideAll(); return }
        legacyPromptOwner?.let { owner ->
            if (!ChatWindowScope.presented(this, owner.page.windowId, ChatApp.WECHAT.packageName)) { overlay.hideAll(); release() }
            return
        }
        val live = readPage(includeMessages = capture != null)
        if (live == null) { release(); overlay.hideAll(); return }
        val previous = capture
        if (overlay.isPanelVisible && previous != null && live.page.identity != previous.page.identity) {
            if (live.page.windowId == previous.page.windowId && live.page.identity.title == previous.page.identity.title && live.page.kind == previous.page.kind) {
                capture = previous.copy(page = live.page)
                if (!contentChanged) { contentChanged = true; overlay.contextChanged() }
            } else if (!legacyIdentityUncertain) {
                legacyIdentityUncertain = true; contentChanged = true; gate.cancel()
                synchronized(this) { apiCall?.cancel(); apiCall = null }
                overlay.contextChanged(identityChanged = true)
            }
        } else if (!overlay.isPanelVisible) overlay.showBubble()
        else if (legacyIdentityUncertain) { legacyIdentityUncertain = false; overlay.contextReconfirmed() }
    }
    private fun release() {
        gate.cancel()
        synchronized(this) { apiCall?.cancel(); apiCall = null }
        capture?.jpeg?.fill(0)
        capture = null
        suggestions = emptyList()
        contentChanged = false
        legacyIdentityUncertain = false
        legacyRefinement = ""; legacyPromptOwner = null
        if (::overlay.isInitialized) overlay.clearNotice()
    }
    private fun closePanel() { overlay.hidePanel(); release(); compatibility.release(); refreshState() }
    private fun pauseByDrag() {
        settings.enabled = false
        overlay.hideAll(); release(); compatibility.release(); compatibility.stopRecognition(); refreshState()
        toast("已暂停小句，可回到主界面重新启用。")
    }
    private fun editPrompt() {
        if (settings.compatibilityMode) { compatibility.editPrompt(); return }
        if (gate.busy() || legacyIdentityUncertain || legacyPromptOwner != null) return
        val captured = capture ?: return
        if (!allowed() || readPage()?.page?.identity != captured.page.identity) { toast("请先重新核对当前会话。"); return }
        legacyPromptOwner = captured
        try {
            overlay.showPrompt(legacyRefinement, { value ->
                val instruction = try { Refinement.validate(value) } catch (failure: ReplyFailure) {
                    legacyPromptOwner = null; toast(failure.kind.message); return@showPrompt
                }
                val token = gate.begin() ?: run { legacyPromptOwner = null; return@showPrompt }
                val started = SystemClock.elapsedRealtime()
                overlay.status("正在核对当前会话…", "基于本次截图和你的补充调整，不会发送聊天消息。")
                main.post(object : Runnable {
                    override fun run() {
                        if (!gate.current(token)) return
                        if (!allowed() || !ChatWindowScope.presented(this@ReplyAccessibilityService, captured.page.windowId, ChatApp.WECHAT.packageName)) {
                            overlay.hideAll(); release(); return
                        }
                        val live = readPage()
                        if (live != null && live.page.windowId == captured.page.windowId && live.page.identity.title == captured.page.identity.title && live.page.kind == captured.page.kind) {
                            legacyPromptOwner = null; legacyRefinement = instruction
                            val reviewed = captured.copy(page = live.page); capture = reviewed
                            overlay.loading(); request(token, reviewed); return
                        }
                        if (live != null || SystemClock.elapsedRealtime() - started > 5000) {
                            gate.finish(token); legacyPromptOwner = null; legacyIdentityUncertain = true; contentChanged = true
                            overlay.replies(suggestions); overlay.contextChanged(identityChanged = true); return
                        }
                        main.postDelayed(this, 80)
                    }
                })
            }, { settleCanceledLegacyPrompt(captured) })
        } catch (_: Exception) { legacyPromptOwner = null; toast("无法打开方向输入框，请稍后重试。") }
    }
    private fun settleCanceledLegacyPrompt(owner: CapturedChat) {
        val started = SystemClock.elapsedRealtime()
        main.post(object : Runnable {
            override fun run() {
                if (legacyPromptOwner !== owner) return
                if (!allowed() || !ChatWindowScope.presented(this@ReplyAccessibilityService, owner.page.windowId, ChatApp.WECHAT.packageName)) {
                    overlay.hideAll(); release(); return
                }
                val live = readPage()
                if (live != null || SystemClock.elapsedRealtime() - started > 5000) {
                    legacyPromptOwner = null
                    if (live == null || live.page.identity.title != owner.page.identity.title || live.page.windowId != owner.page.windowId || live.page.kind != owner.page.kind) {
                        legacyIdentityUncertain = true; contentChanged = true; overlay.contextChanged(identityChanged = true); return
                    }
                    capture = owner.copy(page = live.page); refreshState(); return
                }
                main.postDelayed(this, 80)
            }
        })
    }

    private fun generate() {
        if (settings.compatibilityMode) { compatibility.generate(); return }
        if (!allowed()) { release(); overlay.hideAll(); return }
        if (!settings.configured) { toast("请先检查小句首页的账号与服务连接；本次没有截图或联网。"); return }
        if (gate.busy() || legacyPromptOwner != null) return
        val live = readPage()
        if (live == null) { release(); overlay.hideAll(); toast("请先打开微信文字聊天。语音模式请先切回键盘。"); return }
        var cached = capture
        if (contentChanged) {
            val background = if (cached?.page?.windowId == live.page.windowId && cached.page.identity.title == live.page.identity.title && cached.page.kind == live.page.kind) legacyRefinement else ""
            release(); legacyRefinement = background; cached = null
        }
        if (cached != null && cached.page.identity != live.page.identity) {
            release(); overlay.error(FailureKind.CHANGED.message); return
        }
        val token = gate.begin() ?: return
        overlay.loading()
        if (cached != null) { request(token, cached); return }
        try {
            takeScreenshotOfWindow(live.page.windowId, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    if (!gate.current(token)) { result.hardwareBuffer.close(); return }
                    try {
                        val jpeg = crop(result, live.page)
                        val fresh = readPage()
                        if (fresh?.page?.identity != live.page.identity) {
                            jpeg.fill(0); fail(token, FailureKind.CHANGED); return
                        }
                        val snapshot = CapturedChat(live.page, jpeg)
                        capture = snapshot
                        request(token, snapshot)
                    } catch (_: Exception) { fail(token, FailureKind.CAPTURE) }
                    finally { result.hardwareBuffer.close() }
                }
                override fun onFailure(errorCode: Int) { fail(token, FailureKind.CAPTURE) }
            })
        } catch (_: Exception) { fail(token, FailureKind.CAPTURE) }
    }

    private fun crop(result: ScreenshotResult, page: ChatPage): ByteArray {
        val wrapped = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
            ?: throw ReplyFailure(FailureKind.CAPTURE)
        val software = try { wrapped.copy(Bitmap.Config.ARGB_8888, false) } finally { wrapped.recycle() }
            ?: throw ReplyFailure(FailureKind.CAPTURE)
        try {
            val sx = software.width.toFloat() / page.windowBounds.width
            val sy = software.height.toFloat() / page.windowBounds.height
            val bounds = Rect(
                ((page.crop.left - page.windowBounds.left) * sx).roundToInt().coerceIn(0, software.width),
                ((page.crop.top - page.windowBounds.top) * sy).roundToInt().coerceIn(0, software.height),
                ((page.crop.right - page.windowBounds.left) * sx).roundToInt().coerceIn(0, software.width),
                ((page.crop.bottom - page.windowBounds.top) * sy).roundToInt().coerceIn(0, software.height))
            if (bounds.width() < 100 || bounds.height() < 100) throw ReplyFailure(FailureKind.CAPTURE)
            val cropped = Bitmap.createBitmap(software, bounds.left, bounds.top, bounds.width(), bounds.height())
            try {
                val scale = minOf(1f, 1600f / maxOf(cropped.width, cropped.height))
                val scaled = if (scale < 1f) Bitmap.createScaledBitmap(cropped,
                    (cropped.width * scale).roundToInt().coerceAtLeast(1),
                    (cropped.height * scale).roundToInt().coerceAtLeast(1), true) else cropped
                val labelled = ReplyImage.label(scaled, ChatApp.WECHAT.packageName, page.kind)
                return try { ByteArrayOutputStream().use { stream ->
                    if (!labelled.compress(Bitmap.CompressFormat.JPEG, 82, stream)) throw ReplyFailure(FailureKind.CAPTURE)
                    stream.toByteArray()
                } } finally { if (labelled !== scaled) labelled.recycle(); if (scaled !== cropped) scaled.recycle() }
            } finally { if (cropped !== software) cropped.recycle() }
        } finally { software.recycle() }
    }

    private fun request(token: Long, snapshot: CapturedChat) {
        val previous = suggestions
        val instruction = legacyRefinement
        val started = SystemClock.elapsedRealtime()
        worker.execute {
            try {
                val provider = GenerationProvider(settings)
                val nextCall = provider.newCall(snapshot.jpeg, previous, ChatApp.WECHAT.packageName,
                    snapshot.page.kind, instruction, settings.profileForGeneration())
                synchronized(this) {
                    if (!gate.current(token)) { nextCall.cancel(); return@execute }
                    apiCall = nextCall
                }
                val replies = provider.execute(nextCall)
                main.post {
                    if (!gate.current(token)) return@post
                    if (!allowed() || readPage()?.page?.identity != snapshot.page.identity) { fail(token, FailureKind.CHANGED); return@post }
                    if (gate.finish(token)) { apiCall = null; suggestions = replies; overlay.replies(replies) }
                }
            } catch (error: Exception) {
                val kind = (error as? ReplyFailure)?.kind ?: FailureKind.NETWORK
                Log.i("ReplyAssistant", "generation_error=" + kind.name)
                main.post { fail(token, kind) }
            } finally { Log.i("ReplyAssistant", "generation_ms=" + (SystemClock.elapsedRealtime() - started)) }
        }
    }
    private fun fail(token: Long, kind: FailureKind) {
        if (!gate.finish(token)) return
        synchronized(this) { apiCall?.cancel(); apiCall = null }
        if (kind == FailureKind.CHANGED) { capture?.jpeg?.fill(0); capture = null; suggestions = emptyList() }
        if (kind == FailureKind.CANCELED) return
        overlay.error(kind.message, if (capture == null) "重新读取并生成" else "重试生成", onKeep = if (capture != null && suggestions.isNotEmpty()) {
            { overlay.replies(suggestions); refreshState() }
        } else null)
    }

    private fun choose(reply: ReplySuggestion) {
        if (settings.compatibilityMode) { compatibility.choose(reply); return }
        if (legacyPromptOwner != null) return
        if (legacyIdentityUncertain) { toast("当前会话暂未核对，请先重新生成。"); return }
        if (gate.busy()) return
        val snapshot = capture ?: return
        val live = readPage()
        if (!allowed() || live?.page?.identity != snapshot.page.identity) {
            release(); overlay.error(FailureKind.CHANGED.message); return
        }
        if (live.page.draft.isNotEmpty()) {
            val draft = live.page.draft
            overlay.confirmDraft({ fill(reply, snapshot.page.identity, draft) }, { overlay.replies(suggestions) })
        } else fill(reply, snapshot.page.identity, "")
    }
    private fun fill(reply: ReplySuggestion, identity: ChatIdentity, expectedDraft: String) {
        val live = readPage()
        if (!allowed() || live?.page?.identity != identity) { release(); overlay.error(FailureKind.CHANGED.message); return }
        if (live.page.draft != expectedDraft) {
            overlay.error("草稿刚刚发生了变化，为保留你的输入，请关闭推荐后重新选择。"); return
        }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, reply.text) }
        val accepted = try { live.input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) } catch (_: Exception) { false }
        if (!accepted) { overlay.copyFallback(reply) { overlay.replies(suggestions) }; return }
        main.postDelayed({
            val fresh = readPage()
            if (fresh?.page?.identity != identity || !allowed()) { release(); overlay.hideAll(); return@postDelayed }
            if (fresh.page.draft.replace("\r\n", "\n") == reply.text.replace("\r\n", "\n")) {
                closePanel(); toast("已填入，检查后由你发送。")
            } else overlay.copyFallback(reply) { overlay.replies(suggestions) }
        }, 180)
    }
    private fun copy(reply: ReplySuggestion) {
        if (settings.compatibilityMode) { compatibility.copy(reply); return }
        if (legacyPromptOwner != null) return
        if (legacyIdentityUncertain) { toast("当前会话暂未核对，请先重新生成。"); return }
        writeClipboard(reply)
    }
    private fun writeClipboard(reply: ReplySuggestion) {
        val clip = ClipData.newPlainText("小句回复", reply.text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast("已复制。请核对聊天对象后，在聊天输入框手动粘贴。")
    }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    override fun onInterrupt() { if (::overlay.isInitialized) { overlay.hideAll(); release(); if (::compatibility.isInitialized) { compatibility.release(); compatibility.stopRecognition() } } }
    override fun onUnbind(intent: Intent?): Boolean { cleanup(); return super.onUnbind(intent) }
    override fun onDestroy() { cleanup(); worker.shutdownNow(); super.onDestroy() }
    private fun cleanup() {
        main.removeCallbacksAndMessages(null)
        refreshDueAt = 0L
        if (::overlay.isInitialized) { overlay.hideAll(); release(); if (::compatibility.isInitialized) compatibility.close() }
        if (instance.get() === this) instance.clear()
    }
}

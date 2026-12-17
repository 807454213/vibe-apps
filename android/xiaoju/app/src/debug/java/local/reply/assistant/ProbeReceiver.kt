package local.reply.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.SeekBar
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/** Debug build only. Exports structural metadata, never messages, names, screenshots or credentials. */
class ProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "local.reply.assistant.DIAGNOSE") return
        if (intent.getBooleanExtra("localOcrFixture", false)) {
            val pending = goAsync()
            BetaOcrProbe.run(context) { pending.finish() }; return
        }
        val needInput = listOf("inputDemo", "checkInput", "clearTestDraft").any { intent.getBooleanExtra(it, false) }
        if (!needInput) { collect(context, intent, null, null, null); return }
        val pending = goAsync()
        val instance = ReplyAccessibilityService::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val service = (instance.get(null) as WeakReference<*>).get() as? ReplyAccessibilityService
        if (service == null) { collect(context, intent, null, null, null); pending.finish(); return }
        Thread {
            var target: ChatInputBridge.Target? = null
            var state = "wrong_foreground"
            var cleared: Boolean? = null
            try {
                val focused = service.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                val pkg = focused?.root?.packageName?.toString()
                if (focused != null && pkg != null && pkg == intent.getStringExtra("targetPackage")) {
                    val bridge = ChatInputBridge(service)
                    target = bridge.read(focused.id, pkg)
                    state = bridge.readState
                    val old = target
                    if (intent.getBooleanExtra("clearTestDraft", false) && old != null && Ui.sampleReplies().any { it.text == old.text }) {
                        cleared = bridge.replace(old, "") { AppSettings(context).chatApp(pkg) != null } && bridge.read(focused.id, pkg)?.text?.isEmpty() == true
                    }
                }
            } catch (_: Exception) { state = "read_error" }
            service.mainExecutor.execute {
                try { collect(context, intent, target, state, cleared) } finally { pending.finish() }
            }
        }.start()
    }
    private fun collect(context: Context, intent: Intent, inputTarget: ChatInputBridge.Target?, inputReadState: String?, preCleared: Boolean?) {
        if (intent.action != "local.reply.assistant.DIAGNOSE") return
        val report = JSONObject().put("createdAtMillis", System.currentTimeMillis())
        if (intent.getBooleanExtra("profileInfo", false)) {
            val settings = AppSettings(context)
            val info = JSONObject().put("saved", settings.hasPersonalProfile).put("enabled", settings.usePersonalProfile)
            try {
                val profile = settings.personalProfile()
                val sample = PersonalProfile("QA_Profile_Name", "QA_Profile_Background", "QA_Profile_Quiet", "QA_Profile_Short", "QA_Profile_NoPromises")
                val cipher = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("profile_ciphertext_v1", "").orEmpty()
                info.put("matchesSynthetic", profile == sample).put("effective", settings.profileForGeneration() != null)
                    .put("encryptedStored", settings.hasPersonalProfile && cipher.isNotEmpty() && !cipher.contains("QA_Profile_") && !cipher.contains("nickname"))
            } catch (_: Exception) { info.put("readFailed", true) }
            report.put("personalProfile", info)
        }
        try {
            val field = ReplyAccessibilityService::class.java.getDeclaredField("instance").apply { isAccessible = true }
            val service = (field.get(null) as WeakReference<*>).get() as? ReplyAccessibilityService
            report.put("serviceConnected", service != null)
            if (service != null) {
                report.put("feedbackType", service.serviceInfo.feedbackType)
                report.put("accessibilityTool", service.serviceInfo.isAccessibilityTool)
                report.put("canFocusGesture", service.serviceInfo.capabilities and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0)
                report.put("assistantEnabled", AppSettings(context).enabled)
                report.put("consent", AppSettings(context).consent)
                report.put("skipCropConfirmation", AppSettings(context).skipCropConfirmation)
                val input = service.inputMethod
                val info = input?.currentInputEditorInfo
                val editor = JSONObject().put("started", input?.currentInputStarted == true)
                    .put("session", service.inputSession)
                if (AppSettings(context).chatApp(info?.packageName) != null) {
                    editor.put("package", info!!.packageName).put("inputType", info.inputType).put("imeOptions", info.imeOptions)
                    editor.put("selectionCollapsed", info.initialSelStart == info.initialSelEnd)
                    val resource = try { context.packageManager.getResourcesForApplication(info.packageName).getResourceName(info.fieldId) } catch (_: Exception) { "" }
                    editor.put("fieldResource", resource)
                }
                report.put("editor", editor)
                val controller = ReplyAccessibilityService::class.java.getDeclaredField("compatibility").apply { isAccessible = true }.get(service) as CompatibilityController
                report.put("fillStage", controller.fillStage)
                val fillBridge = CompatibilityController::class.java.getDeclaredField("inputBridge").apply { isAccessible = true }.get(controller) as ChatInputBridge
                report.put("fillReadState", fillBridge.readState).put("focusState", fillBridge.focusState)
                if (intent.getStringExtra("targetPackage") == ChatApp.QQ.packageName && intent.getBooleanExtra("inspectEditorNodes", false)) {
                    report.put("recognizedNow", CompatibilityController::class.java.getDeclaredMethod("currentWindow")
                        .apply { isAccessible = true }.invoke(controller) != null)
                    val inputs = JSONArray()
                    var visited = 0
                    fun inspectEditor(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
                        if (depth > 45 || visited++ >= 1800) return
                        if (node.isEditable || node.viewIdResourceName == "com.tencent.mobileqq:id/input") {
                            val rect = Rect().also(node::getBoundsInScreen)
                            inputs.put(JSONObject().put("viewId", node.viewIdResourceName).put("widget", node.className)
                                .put("focused", node.isFocused).put("editable", node.isEditable).put("visible", node.isVisibleToUser)
                                .put("enabled", node.isEnabled).put("password", node.isPassword).put("textIsNull", node.text == null)
                                .put("selectionStart", node.textSelectionStart).put("selectionEnd", node.textSelectionEnd)
                                .put("showingHint", node.isShowingHintText).put("hasHint", !node.hintText.isNullOrEmpty())
                                .put("movement", node.movementGranularities)
                                .put("bounds", rect.toShortString()).put("actions", JSONArray(node.actionList.map { it.id })))
                        }
                        for (i in 0 until node.childCount.coerceAtMost(250)) node.getChild(i)?.let { inspectEditor(it, depth + 1) }
                    }
                    service.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                        it.root?.packageName?.toString() == ChatApp.QQ.packageName }?.root?.let { inspectEditor(it, 0) }
                    report.put("inputNodes", inputs)
                }
                report.put("transitionState", controller.transitionState)
                report.put("identityUncertain", controller.identityUncertain)
                report.put("refinementLength", (CompatibilityController::class.java.getDeclaredField("refinement").apply { isAccessible = true }.get(controller) as String).length)
                val existingSnapshot = CompatibilityController::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(controller)
                if (existingSnapshot != null) {
                    val capturedWindow = existingSnapshot.javaClass.getDeclaredField("window").apply { isAccessible = true }.get(existingSnapshot)
                    val scene = capturedWindow.javaClass.getDeclaredField("scene").apply { isAccessible = true }.get(capturedWindow) as? DetectedChat
                    report.put("chatKind", scene?.kind?.name)
                }
                val vision = CompatibilityController::class.java.getDeclaredField("vision").apply { isAccessible = true }.get(controller) as LocalWechatVision
                report.put("localVision", JSONObject().put("enabled", AppSettings(context).localWechatVision)
                    .put("state", vision.state).put("engineInitialized", vision.engineInitialized).put("composer", vision.composerFound)
                    .put("headerLines", vision.headerLines).put("footerLines", vision.footerLines).put("headerHasOverlay", vision.headerHasOverlay)
                    .put("headerShapes", JSONArray(vision.headerShapes)).put("geometry", JSONArray(vision.geometry)))
                report.getJSONObject("localVision").put("lastCaptureAgeMs", android.os.SystemClock.elapsedRealtime() - vision.lastScreenshotAt)
                service.clearCache()
                report.put("enabledApplicationCount", AppSettings(context).enabledChatPackages.size)
                val windows = JSONArray()
                service.windows.forEach { window ->
                    val item = JSONObject().put("id", window.id).put("type", window.type)
                        .put("focused", window.isFocused).put("active", window.isActive)
                    val bounds = Rect().also { window.getBoundsInScreen(it) }
                    item.put("bounds", bounds.toShortString())
                    val root = window.root
                    item.put("package", root?.packageName?.toString().orEmpty())
                    windows.put(item)
                }
                report.put("windows", windows)
                if (intent.getBooleanExtra("contentChangeDemo", false) && intent.getStringExtra("targetPackage") == ChatApp.WECHAT.packageName &&
                    service.windows.any { it.isFocused && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == ChatApp.WECHAT.packageName }) {
                    val pendingSnapshot = CompatibilityController::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(controller)
                    if (pendingSnapshot != null) {
                        CompatibilityController::class.java.getDeclaredField("contentChanged").apply { isAccessible = true }.setBoolean(controller, true)
                        val noticeOverlay = ReplyAccessibilityService::class.java.getDeclaredField("overlay").apply { isAccessible = true }.get(service) as ReplyOverlay
                        noticeOverlay.contextChanged()
                    }
                    report.put("contentChangeDemo", true)
                }
                val overlay = ReplyAccessibilityService::class.java.getDeclaredField("overlay").apply { isAccessible = true }.get(service) as ReplyOverlay
                if (intent.getBooleanExtra("failureDemo", false) && intent.getStringExtra("targetPackage") != null &&
                    ChatWindowScope.presented(service, reportWindowId(controller), intent.getStringExtra("targetPackage")!!)) {
                    val demoSnapshot = CompatibilityController::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(controller)
                    if (demoSnapshot != null && (demoSnapshot.javaClass.getDeclaredField("jpeg").apply { isAccessible = true }.get(demoSnapshot) as ByteArray).isEmpty()) {
                        val demoGate = CompatibilityController::class.java.getDeclaredField("gate").apply { isAccessible = true }.get(controller) as RequestGate
                        demoGate.begin()?.let { token ->
                            CompatibilityController::class.java.getDeclaredMethod("fail", Long::class.javaPrimitiveType, FailureKind::class.java)
                                .apply { isAccessible = true }.invoke(controller, token, FailureKind.NETWORK)
                            report.put("failureDemo", true)
                        }
                    }
                }
                report.put("promptEditing", overlay.isEditingPrompt)
                val promptEditor = ReplyOverlay::class.java.getDeclaredField("promptInput").apply { isAccessible = true }.get(overlay) as? android.widget.EditText
                val sampleInstruction = "这是同事群，简短客气一点，不替我承诺。"
                if (intent.getBooleanExtra("setPromptDemo", false) && promptEditor != null &&
                    (promptEditor.text.isEmpty() || promptEditor.text.toString() == sampleInstruction)) {
                    promptEditor.setText(sampleInstruction); promptEditor.setSelection(promptEditor.length())
                    report.put("promptDemoSet", true)
                }
                report.put("promptMatchesDemo", promptEditor?.text?.toString() == sampleInstruction)
                if (intent.getBooleanExtra("resumeAssistantDemo", false) && AppSettings(context).consent &&
                    intent.getStringExtra("targetPackage") == ChatApp.WECHAT.packageName && service.windows.any {
                        it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused && it.root?.packageName?.toString() == ChatApp.WECHAT.packageName }) {
                    AppSettings(context).enabled = true; ReplyAccessibilityService.refresh(); report.put("assistantResumed", true)
                }
                val inputDemo = intent.getBooleanExtra("inputDemo", false)
                val inspectInput = inputDemo || intent.getBooleanExtra("checkInput", false) || intent.getBooleanExtra("clearTestDraft", false)
                var safeDemo = false
                if (inspectInput) {
                    val focused = service.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                    val pkg = focused?.root?.packageName?.toString()
                    if (focused != null && pkg != null && pkg == intent.getStringExtra("targetPackage")) {
                        val current = inputTarget
                        safeDemo = current != null && (current.text.isEmpty() || Ui.sampleReplies().any { it.text == current.text })
                        report.put("inputState", JSONObject().put("available", current != null).put("empty", current?.text?.isEmpty())
                            .put("length", current?.text?.length).put("viaIme", current?.viaIme)
                            .put("matchesSample", current != null && Ui.sampleReplies().any { it.text == current.text }))
                        report.put("inputReadState", inputReadState)
                        if (preCleared != null) report.put("testDraftCleared", preCleared)
                    }
                }
                val closedInputDemo = intent.getBooleanExtra("closedInputDemo", false) && intent.getStringExtra("targetPackage") == ChatApp.WECHAT.packageName &&
                    vision.state == "chat" && AppSettings(context).localWechatVision && service.windows.none { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } &&
                    service.windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused && it.root?.packageName?.toString() == ChatApp.WECHAT.packageName }
                val layoutPackage = intent.getStringExtra("targetPackage")
                val layoutDemo = intent.getBooleanExtra("layoutDemo", false) && AppSettings(context).chatApp(layoutPackage) != null &&
                    service.windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused && it.root?.packageName?.toString() == layoutPackage }
                if (((intent.getBooleanExtra("syntheticReplies", false) && !AppSettings(context).configured) || (inputDemo && safeDemo) || closedInputDemo || layoutDemo) && AppSettings(context).compatibilityMode) {
                    val controller = ReplyAccessibilityService::class.java.getDeclaredField("compatibility").apply { isAccessible = true }.get(service) as CompatibilityController
                    val window = CompatibilityController::class.java.getDeclaredMethod("currentWindow").apply { isAccessible = true }.invoke(controller)
                    if (window != null) {
                        overlay.hidePanel(); controller.release()
                        val epoch = CompatibilityController::class.java.getDeclaredField("epoch").apply { isAccessible = true }.getLong(controller)
                        val snapshotClass = CompatibilityController::class.java.declaredClasses.single { it.simpleName == "Snapshot" }
                        val snapshot = snapshotClass.declaredConstructors.single().apply { isAccessible = true }.newInstance(window, epoch, ByteArray(0))
                        CompatibilityController::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.set(controller, snapshot)
                        val replies = if (layoutDemo && intent.getBooleanExtra("longReplies", false)) {
                            val length = if (intent.getBooleanExtra("oversizedReplies", false)) 280 else 60
                            val phrase = "可以先把眼前的安排说清楚，再看看对方最在意哪一点，不用急着一次把所有事情都决定下来。"
                            (1..3).map { ReplySuggestion("模拟方向$it", "$it，" + phrase.repeat(8).take(length - 2)) }
                        } else Ui.sampleReplies()
                        CompatibilityController::class.java.getDeclaredField("suggestions").apply { isAccessible = true }.set(controller, replies)
                        overlay.replies(replies)
                        report.put("syntheticReplies", true)
                        report.put("inputDemo", inputDemo)
                        report.put("closedInputDemo", closedInputDemo)
                        report.put("layoutDemo", layoutDemo)
                    }
                }
                val views = JSONArray()
                val allowedLabels = setOf("确认本次截图选区", "确认选区并生成", "模型设置", "关闭推荐并取消请求",
                    "小句，点击获取接话建议，拖动可调整位置", "选区上边界", "选区下边界", "换一批", "替换草稿", "保留草稿", "复制这条回复", "返回候选", "重新生成", "暂时保留",
                    "调整方向", "调整方向输入框", "应用调整", "取消调整", "拖到这里关闭悬浮球", "松手关闭", "保留原候选")
                fun inspect(view: View) {
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val raw = (view as? TextView)?.text?.toString().orEmpty()
                    val description = view.contentDescription?.toString().orEmpty()
                    val item = JSONObject().put("class", view.javaClass.simpleName)
                        .put("bounds", JSONArray(listOf(location[0], location[1], location[0] + view.width, location[1] + view.height)))
                        .put("clickable", view.isClickable).put("visible", view.isShown).put("textLength", raw.length)
                    if (raw in allowedLabels) item.put("label", raw)
                    else if (description in allowedLabels) item.put("label", description)
                    else if (view.tag is String && view.tag.toString().matches(Regex("候选[123]"))) item.put("label", view.tag.toString())
                    if (view is SeekBar) item.put("progress", view.progress)
                    if (view.tag == "replyBody" && view is android.widget.ScrollView) {
                        item.put("role", "replyBody").put("contentHeight", view.getChildAt(0)?.height ?: 0)
                    }
                    if (view.javaClass.simpleName == "BubbleView") {
                        item.put("backgroundColor", (view.background as? android.graphics.drawable.GradientDrawable)?.color?.defaultColor)
                    }
                    views.put(item)
                    if (view is ViewGroup) for (index in 0 until view.childCount) inspect(view.getChildAt(index))
                }
                for (name in listOf("bubble", "panel", "prompt", "dropTarget")) {
                    val view = ReplyOverlay::class.java.getDeclaredField(name).apply { isAccessible = true }.get(overlay) as? View
                    if (view != null) inspect(view)
                }
                report.put("overlay", views)
            }
        } catch (_: Exception) { report.put("probeError", true) }
        File(context.cacheDir, "bridge-diagnostic.json").writeText(report.toString())
    }
    private fun reportWindowId(controller: CompatibilityController): Int {
        val snapshot = CompatibilityController::class.java.getDeclaredField("snapshot").apply { isAccessible = true }.get(controller) ?: return -1
        val window = snapshot.javaClass.getDeclaredField("window").apply { isAccessible = true }.get(snapshot)
        return window.javaClass.getDeclaredField("id").apply { isAccessible = true }.getInt(window)
    }
}

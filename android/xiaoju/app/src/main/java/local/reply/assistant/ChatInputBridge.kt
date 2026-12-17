package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Rect
import android.graphics.Path
import android.os.Bundle
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Only called for a user-selected suggestion. Drafts stay in memory on this phone. */
class ChatInputBridge(private val service: AccessibilityService) {
    var readState = "idle"; private set
    var focusState = "idle"; private set
    data class Target(val windowId: Int, val pkg: String, val key: String, val session: Long,
                      val text: String, val start: Int, val end: Int, val viaIme: Boolean)
    private fun session() = (service as? ReplyAccessibilityService)?.inputSession ?: 0L
    private fun window(id: Int, pkg: String): AccessibilityWindowInfo? {
        val settings = AppSettings(service)
        if (!settings.enabled || !settings.consent || !settings.directFill || settings.chatApp(pkg) == null) return null
        if (!service.getSystemService(PowerManager::class.java).isInteractive || service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        val apps = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val current = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: return null
        return current.takeIf { it.id == id && it.root?.packageName?.toString() == pkg }
    }
    private fun focused(window: AccessibilityWindowInfo): AccessibilityNodeInfo? {
        val root = window.root ?: return null
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        val bounds = Rect().also(window::getBoundsInScreen)
        val rect = Rect().also(node::getBoundsInScreen)
        val editor = node.takeIf { it.isVisibleToUser && it.isEnabled && it.isEditable && !it.isPassword && it.windowId == window.id &&
            it.packageName == root.packageName && rect.top > bounds.top + bounds.height() * .32 &&
            rect.width() > bounds.width() * .2 && rect.height() > 0 } ?: return null
        if (QQComposer.isField(editor.packageName?.toString(), editor.viewIdResourceName, editor.className?.toString())) {
            val matching = root.findAccessibilityNodeInfosByViewId("com.tencent.mobileqq:id/input")
                .count { it.isVisibleToUser && it.isEditable && it.windowId == window.id }
            if (matching != 1) return null
        }
        return editor
    }
    private fun nodeKey(node: AccessibilityNodeInfo): String {
        if (QQComposer.isField(node.packageName?.toString(), node.viewIdResourceName, node.className?.toString()))
            return "node:" + node.viewIdResourceName + ":" + node.className
        val rect = Rect().also(node::getBoundsInScreen)
        return "node:" + node.viewIdResourceName.orEmpty() + ":" + node.className + ":" + rect.toShortString()
    }
    private fun nodeText(node: AccessibilityNodeInfo): String? = QQComposer.text(
        node.packageName?.toString(), node.viewIdResourceName, node.className?.toString(), node.text?.toString(),
        !node.hintText.isNullOrEmpty(), node.movementGranularities,
        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT },
        node.actionList.any { it.id in setOf(AccessibilityNodeInfo.ACTION_SET_SELECTION,
            AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY,
            AccessibilityNodeInfo.ACTION_COPY, AccessibilityNodeInfo.ACTION_CUT) })
    /** Only focuses an editor; text is read and written later through the normal checked path. */
    fun activate(windowId: Int, pkg: String, crop: Box, point: ComposerFocus.Point?,
                 stillAllowed: () -> Boolean, result: (Boolean) -> Unit) {
        try {
            focusState = "checking_window"
            service.clearCache()
            val current = window(windowId, pkg)
            if (current == null || !stillAllowed()) { result(false); return }
            val bounds = Rect().also(current::getBoundsInScreen)
            val candidates = ArrayList<AccessibilityNodeInfo>()
            var visited = 0
            fun visit(node: AccessibilityNodeInfo, depth: Int) {
                if (depth > 45 || visited++ >= 1800) return
                val rect = Rect().also(node::getBoundsInScreen)
                if (node.isEditable && !node.isPassword && node.isVisibleToUser && node.windowId == windowId &&
                    node.packageName?.toString() == pkg && rect.width() > bounds.width() * .2 && rect.height() > 0 &&
                    rect.top >= crop.bottom - 8 * service.resources.displayMetrics.density &&
                    rect.top > bounds.top + bounds.height() * .32) candidates.add(node)
                for (i in 0 until node.childCount.coerceAtMost(250)) node.getChild(i)?.let { visit(it, depth + 1) }
            }
            current.root?.let { visit(it, 0) }
            focusState = "candidates:" + candidates.size
            if (candidates.size == 1) {
                if (!stillAllowed() || window(windowId, pkg) == null) { result(false); return }
                val node = candidates.single()
                val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                val focused = !clicked && node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                focusState = "node:click=$clicked;focus=$focused"
                result(clicked || focused)
                return
            }
            // No coordinate fallback for other apps, multiple editors, or a visible keyboard.
            if (candidates.isNotEmpty() || pkg != ChatApp.WECHAT.packageName || point == null ||
                service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ||
                !stillAllowed() || window(windowId, pkg) == null) { result(false); return }
            val path = Path().apply { moveTo(point.x, point.y) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
            val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) { result(true) }
                override fun onCancelled(gestureDescription: GestureDescription) { result(false) }
            }, null)
            if (!accepted) result(false)
        } catch (_: Exception) { result(false) }
    }
    fun read(windowId: Int, pkg: String, expected: Target? = null): Target? { return try {
        readState = "window"
        val current = window(windowId, pkg) ?: return null
        readState = "focused_node"
        service.clearCache()
        val node = focused(current)
        if (expected?.viaIme != true && node != null) {
            val text = nodeText(node)
            if (text != null && text.length < InputSafety.LIMIT) {
                val target = Target(windowId, pkg, nodeKey(node), session(), text, node.textSelectionStart, node.textSelectionEnd, false)
                readState = "node_available"
                return target.takeIf { expected == null || sameEditor(expected, it) }
            }
        }
        readState = "ime_window"
        if (expected != null && !expected.viaIme) return null
        if (service.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) return null
        readState = "ime_binding"
        val input = service.inputMethod ?: return null
        val info = input.currentInputEditorInfo ?: return null
        if (!input.currentInputStarted || info.packageName != pkg || !InputSafety.safeType(info.inputType)) return null
        val resource = try { service.packageManager.getResourcesForApplication(pkg).getResourceName(info.fieldId) } catch (_: Exception) { "" }
        val known = when (pkg) {
            "com.tencent.mm" -> resource == "com.tencent.mm:id/bkk"
            "com.tencent.mobileqq" -> resource == "com.tencent.mobileqq:id/input"
            else -> false
        }
        readState = "ime_field"
        if (node == null && (!known || (info.inputType and 0x20000) == 0)) return null
        val version = session()
        readState = "ime_context_null"
        val surrounding = input.currentInputConnection?.getSurroundingText(InputSafety.LIMIT, InputSafety.LIMIT, 0) ?: return null
        val text = surrounding.text.toString()
        readState = "context_shape:${text.length},${surrounding.offset},${surrounding.selectionStart},${surrounding.selectionEnd}"
        val tracked = service as? ReplyAccessibilityService
        val offset = InputSafety.offset(surrounding.offset, surrounding.selectionStart, surrounding.selectionEnd,
            tracked?.inputSelectionStart ?: -1, tracked?.inputSelectionEnd ?: -1) ?: return null
        if (!InputSafety.complete(text.length, offset, surrounding.selectionStart, surrounding.selectionEnd,
                (service as? ReplyAccessibilityService)?.composingActive == true) || version != session()) return null
        val target = Target(windowId, pkg, "ime:${info.fieldId}", version, text, surrounding.selectionStart, surrounding.selectionEnd, true)
        readState = "ime_available"
        target.takeIf { expected == null || sameEditor(expected, it) }
    } catch (_: Exception) { null } }
    fun sameEditor(a: Target, b: Target) = a.windowId == b.windowId && a.pkg == b.pkg && a.key == b.key && a.session == b.session
    /** One attempt only. Never invokes an editor action, send key, clipboard paste, or retry. */
    fun replace(expected: Target, reply: String, stillAllowed: () -> Boolean): Boolean { return try {
        val now = read(expected.windowId, expected.pkg, expected) ?: return false
        if (!InputSafety.unchanged(expected.text, now.text) || !stillAllowed()) return false
        if (expected.viaIme) {
            val input = service.inputMethod ?: return false
            val connection = input.currentInputConnection ?: return false
            run {
                // Select-all verifies the complete draft, including editors with unknown context offsets.
                connection.performContextMenuAction(android.R.id.selectAll)
                val selected = read(expected.windowId, expected.pkg, expected) ?: return false
                if (selected.text != expected.text || selected.start != 0 || selected.end != expected.text.length || !stillAllowed()) {
                    if (session() == expected.session && expected.start >= 0 && expected.end >= expected.start)
                        connection.setSelection(expected.start, expected.end)
                    return false
                }
            }
            if (session() != expected.session || window(expected.windowId, expected.pkg) == null) return false
            connection.commitText(reply, 1, null)
            true
        } else {
            val current = window(expected.windowId, expected.pkg) ?: return false
            val node = focused(current) ?: return false
            if (nodeKey(node) != expected.key || nodeText(node) != expected.text || !stillAllowed()) return false
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, reply)
            })
        }
    } catch (_: Exception) { false } }
}

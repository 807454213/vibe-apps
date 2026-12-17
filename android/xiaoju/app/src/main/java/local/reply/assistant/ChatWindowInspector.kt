package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.security.MessageDigest


/** Reads layout and header metadata. Never requests editor text or chat message text. */
class ChatWindowInspector(private val service: AccessibilityService) {
    fun inspect(window: AccessibilityWindowInfo, app: ChatApp, bounds: Box, watchContent: Boolean = false): DetectedChat? {
        val root = window.root ?: return null
        val elements = ArrayList<UiElement>()
        val references = ArrayList<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo, parent: Int, depth: Int) {
            if (depth > 45 || elements.size >= 1800) return
            val index = elements.size
            val rect = Rect().also(node::getBoundsInScreen)
            elements.add(UiElement(index, parent, Box(rect.left, rect.top, rect.right, rect.bottom),
                widget = node.className?.toString().orEmpty(), viewId = node.viewIdResourceName.orEmpty(),
                editable = node.isEditable && !node.isPassword, scrollable = node.isScrollable, visible = node.isVisibleToUser))
            references.add(node)
            for (child in 0 until node.childCount.coerceAtMost(250)) node.getChild(child)?.let { visit(it, index, depth + 1) }
        }
        visit(root, -1, 0)
        val headerBottom = elements.filter { it.visible && it.bounds.width > bounds.width * .65 &&
            it.bounds.height > bounds.height * .18 && (it.scrollable || it.widget.contains("ListView") || it.widget.contains("RecyclerView")) }
            .maxByOrNull { it.bounds.area }?.bounds?.top
        val headers = elements.map { element ->
            if (headerBottom != null && element.visible && !element.editable && element.bounds.height > 0 &&
                element.bounds.bottom <= headerBottom + 6 * service.resources.displayMetrics.density) {
                val node = references[element.index]
                element.copy(text = node.text?.toString().orEmpty(), description = node.contentDescription?.toString().orEmpty())
            } else element
        }
        val detected = ChatDetection.fromNodes(app, headers, bounds, window.id, service.resources.displayMetrics.density) ?: return null
        if (!watchContent || detected.crop == null) return detected
        // Only while candidates exist; hash visible body nodes without retaining or exporting their text.
        val digest = MessageDigest.getInstance("SHA-256")
        for (element in elements) {
            if (!element.visible || element.editable || !detected.crop.contains(element.bounds)) continue
            val node = references[element.index]
            digest.update(node.text?.toString().orEmpty().toByteArray())
            digest.update(0)
            digest.update(node.contentDescription?.toString().orEmpty().toByteArray())
            digest.update(0)
        }
        return detected.copy(contentKey = "t:" + digest.digest().joinToString("") { "%02x".format(it) }, sampleId = android.os.SystemClock.elapsedRealtime())
    }
}

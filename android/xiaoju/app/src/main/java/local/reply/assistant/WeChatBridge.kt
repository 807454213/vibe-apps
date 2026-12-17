package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

data class LiveChat(val page: ChatPage, val input: AccessibilityNodeInfo)

class WeChatBridge(private val service: AccessibilityService) {
    fun read(includeMessages: Boolean = true): LiveChat? {
        val appWindows = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val window = appWindows.firstOrNull { it.isFocused } ?: appWindows.firstOrNull { it.isActive } ?: return null
        val root = window.root ?: return null
        val packageName = root.packageName?.toString() ?: return null
        if (packageName != "com.tencent.mm") return null
        val windowRect = Rect().also { window.getBoundsInScreen(it) }
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val elements = ArrayList<UiElement>()
        fun visit(node: AccessibilityNodeInfo, parent: Int, depth: Int) {
            if (nodes.size >= 1800 || depth > 45) return
            val index = nodes.size
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            nodes.add(node)
            elements.add(UiElement(index, parent, Box(bounds.left, bounds.top, bounds.right, bounds.bottom),
                "", "",
                node.className?.toString().orEmpty(), node.viewIdResourceName.orEmpty(),
                node.isEditable || node.className?.toString()?.endsWith("EditText") == true,
                node.isScrollable, node.isVisibleToUser))
            for (childIndex in 0 until node.childCount.coerceAtMost(250)) node.getChild(childIndex)?.let { visit(it, index, depth + 1) }
        }
        visit(root, -1, 0)
        val headerBottom = elements.filter { it.visible && (it.scrollable || it.widget.contains("ListView") || it.widget.contains("RecyclerView")) }
            .minOfOrNull { it.bounds.top }
        val readable = elements.map { element ->
            val shouldRead = includeMessages || (headerBottom != null && element.bounds.bottom <= headerBottom + 6 * service.resources.displayMetrics.density)
            if (shouldRead) element.copy(text = nodes[element.index].text?.toString().orEmpty(),
                description = nodes[element.index].contentDescription?.toString().orEmpty()) else element
        }
        val page = WeChatPageClassifier.analyze(readable,
            Box(windowRect.left, windowRect.top, windowRect.right, windowRect.bottom), window.id,
            packageName, service.resources.displayMetrics.density) ?: return null
        return LiveChat(page, nodes.getOrNull(page.input.index) ?: return null)
    }
}

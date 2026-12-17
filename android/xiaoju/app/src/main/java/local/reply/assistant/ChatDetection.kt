package local.reply.assistant

import java.security.MessageDigest

data class ChatApp(val packageName: String, val label: String) {
    companion object {
        val WECHAT = ChatApp("com.tencent.mm", "微信")
        val QQ = ChatApp("com.tencent.mobileqq", "QQ")
        val entries = listOf(WECHAT, QQ)
        fun fromPackage(value: String?) = entries.firstOrNull { it.packageName == value }
    }
}

data class DetectedChat(val crop: Box?, val contactKey: String?, val method: String, val composer: Box? = null,
                        val contentKey: String? = null, val sampleId: Long? = null, val kind: ChatKind = ChatKind.PRIVATE)

object ChatDetection {
    fun fromNodes(app: ChatApp, nodes: List<UiElement>, bounds: Box, windowId: Int, density: Float): DetectedChat? {
        val page = ChatPageClassifier.analyze(nodes, bounds, windowId, app.packageName, density) ?: return null
        val key = MessageDigest.getInstance("SHA-256").digest((page.kind.name + ":" + page.identity.title).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return DetectedChat(page.crop, key, "nodes", kind = page.kind)
    }
}

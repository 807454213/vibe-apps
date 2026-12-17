package local.reply.assistant

enum class ChatKind { PRIVATE, GROUP, UNKNOWN }

object GroupTitle {
    private val count = Regex("[（(]\\s*\\d{1,6}\\s*(?:人)?\\s*[)）]\\s*$")
    fun isGroup(title: String) = count.containsMatchIn(title) || title.contains("群聊")
    fun identity(title: String, kind: ChatKind) = if (kind == ChatKind.GROUP) title.replace(count, "").trim() else title.trim()
}

object Refinement {
    const val LIMIT = 1000
    fun validate(value: String): String {
        val clean = value.replace("\r\n", "\n").trim()
        if (clean.length > LIMIT || clean.any { it.code < 32 && it != '\n' && it != '\t' })
            throw ReplyFailure(FailureKind.INSTRUCTION)
        return clean
    }
}

object BubbleDismiss {
    fun contains(area: Box, x: Float, y: Float) = area.width > 0 && area.height > 0 &&
        x >= area.left && x <= area.right && y >= area.top && y <= area.bottom
}

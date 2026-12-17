package local.reply.assistant

/** Exact acknowledgement of this request's write; unrelated edits still cancel it. */
data class InputEdit(val token: Long, val windowId: Int, val pkg: String, val text: String) {
    fun matches(windowId: Int, pkg: String?, texts: List<CharSequence>) =
        this.windowId == windowId && this.pkg == pkg && texts.size == 1 && texts.single().toString() == text
}

/** The measured QQ composer exposes an empty native EditText as null without text actions. */
object QQComposer {
    fun isField(pkg: String?, id: String?, widget: String?) = pkg == "com.tencent.mobileqq" &&
        id == "com.tencent.mobileqq:id/input" && widget == "android.widget.EditText"
    fun text(pkg: String?, id: String?, widget: String?, raw: String?, hasHint: Boolean,
             movement: Int, canSetText: Boolean, hasTextActions: Boolean): String? {
        if (raw != null) return raw
        return if (isField(pkg, id, widget) && !hasHint && movement == 0 && canSetText && !hasTextActions) "" else null
    }
}

object InputSafety {
    const val LIMIT = 8192
    fun offset(reported: Int, start: Int, end: Int, absoluteStart: Int, absoluteEnd: Int): Int? {
        if (reported >= 0) return reported
        if (reported != -1 || absoluteStart < 0 || absoluteEnd < absoluteStart) return null
        val first = absoluteStart - start
        return first.takeIf { it >= 0 && absoluteEnd - end == it }
    }
    fun safeType(type: Int): Boolean = (type and 0x0f) == 1 && (type and 0xff0) !in setOf(0x80, 0x90, 0xe0)
    fun complete(textLength: Int, offset: Int, start: Int, end: Int, composing: Boolean = false) =
        !composing && textLength in 0 until LIMIT && offset == 0 && start in 0..textLength && end in start..textLength
    fun unchanged(expected: String, actual: String) = expected == actual
    fun verified(expected: String, actual: String) = expected.replace("\r\n", "\n") == actual.replace("\r\n", "\n")
    fun insertion(text: String) = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
}

object KeyboardLayout {
    data class Area(val bottomOffset: Int, val maximum: Int, val keyboardTop: Int?)
    fun area(height: Int, status: Int, keyboardTop: Int?, density: Float, fraction: Float): Area {
        val top = keyboardTop?.takeIf { it > status + 180 * density && it < height - 80 * density }
        val bottom = if (top != null) top - (56 * density).toInt() else height
        val available = (bottom - status).coerceAtLeast(1)
        val cap = if (top != null) if (fraction > .8f) .94f else .78f else fraction
        return Area(height - bottom, (available * cap).toInt().coerceAtLeast(1), top)
    }
}

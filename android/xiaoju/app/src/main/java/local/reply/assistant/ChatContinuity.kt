package local.reply.assistant

/** Keeps only an entry affordance during recognition gaps; never grants read/write access. */
class ChatPresence {
    private var scope = ""
    private var seenAt: Long? = null
    fun visible(scope: String, recognized: Boolean, nonChat: Boolean, now: Long): Boolean {
        if (this.scope != scope) { this.scope = scope; seenAt = null }
        if (nonChat) { seenAt = null; return false }
        if (recognized) { seenAt = now; return true }
        return seenAt?.let { now - it in 0..2200 } == true
    }
    fun reset() { scope = ""; seenAt = null }
}

/** Only compact, in-memory image samples or text digests. No message text is retained here. */
object ContentSignature {
    fun visual(width: Int, height: Int, light: (Int, Int) -> Int): String {
        if (width < 16 || height < 24) return ""
        return "v:" + buildString {
            for (row in 0 until 24) for (column in 0 until 16) {
                var total = 0
                for (dy in 1..3) for (dx in 1..3) {
                    val x = ((column + dx / 4f) * width / 16).toInt().coerceIn(0, width - 1)
                    val y = ((row + dy / 4f) * height / 24).toInt().coerceIn(0, height - 1)
                    total += light(x, y)
                }
                append(('A'.code + (total / 9 / 8).coerceIn(0, 31)).toChar())
            }
        }
    }
    fun differs(first: String, next: String): Boolean {
        if (!first.startsWith("v:") || !next.startsWith("v:") || first.length != next.length) return first != next
        return first.indices.drop(2).count { kotlin.math.abs(first[it].code - next[it].code) >= 2 } >= 6
    }
}

/** A layout reflow is a new viewport, while two changed samples indicate updated chat content. */
class ConversationWatch {
    private var layout = ""
    private var baseline: String? = null
    private var changes = 0
    private var lastSample: Long? = null
    fun reset() { layout = ""; baseline = null; changes = 0; lastSample = null }
    fun observe(layout: String, signature: String?, sampleId: Long? = null): Boolean {
        if (signature.isNullOrEmpty()) return false
        if (this.layout != layout || baseline == null) {
            this.layout = layout; baseline = signature; changes = 0; lastSample = sampleId; return false
        }
        if (sampleId != null && sampleId == lastSample) return false
        lastSample = sampleId
        changes = if (ContentSignature.differs(baseline!!, signature)) changes + 1 else 0
        return changes >= 2
    }
}

object CandidateLayout {
    data class Area(val y: Int, val maximum: Int)
    fun area(height: Int, status: Int, keyboardTop: Int?, density: Float): Area {
        val margin = (8 * density).toInt()
        val bottom = minOf(height / 2, keyboardTop?.takeIf { it > status + 100 * density }
            ?.minus((56 * density).toInt()) ?: height / 2)
        return Area(margin, (bottom - status - margin * 2).coerceAtLeast(1))
    }
}

/** Select the title's main text row, as the node classifier does; exclude small OCR fragments below it. */
object HeaderTitle {
    data class Line(val text: String, val bounds: Box)
    fun select(lines: List<Line>): String? {
        val main = lines.filter { it.bounds.height > 0 && it.text.isNotBlank() && !it.text.contains("正在输入") }
            .maxByOrNull { it.bounds.height } ?: return null
        val center = (main.bounds.top + main.bounds.bottom) / 2f
        return lines.filter { it.bounds.height >= main.bounds.height * .65 &&
            kotlin.math.abs((it.bounds.top + it.bounds.bottom) / 2f - center) < main.bounds.height * .45 }
            .sortedBy { it.bounds.left }.joinToString("") { it.text.replace(Regex("\\s+"), "") }.takeIf { it.isNotBlank() }
    }
}

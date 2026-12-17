package local.reply.assistant

import java.security.MessageDigest
import kotlin.math.abs

/** Pure local rules. No pixels, recognized text or identity are persisted. */
object WechatVisualRules {
    data class Result(val chat: Boolean, val contactKey: String? = null, val nonChat: Boolean = false, val kind: ChatKind = ChatKind.UNKNOWN)
    fun classify(header: List<String>, footer: List<String>, composer: Boolean, primaryTitle: String? = null): Result {
        fun clean(s: String) = s.replace(Regex("\\s+"), "").trim()
        val top = header.map(::clean).filter { it.isNotBlank() }
        val bottom = footer.map(::clean)
        val tabs = setOf("微信", "通讯录", "通訊錄", "发现", "發現", "我", "WeChat", "Contacts", "Discover", "Me")
        if (bottom.count { it in tabs } >= 2) return Result(false, nonChat = true)
        val blocked = setOf("微信", "通讯录", "通訊錄", "发现", "我", "搜索", "设置", "聊天信息", "群聊信息", "群资料", "群设置", "群成员", "朋友圈", "支付", "服务", "收藏", "聊天记录", "Search", "Settings")
        if (top.isEmpty()) return Result(false)
        if (top.any { it in blocked || it.startsWith("搜索") }) return Result(false, nonChat = true)
        if (!composer && bottom.none { it.contains("按住说话") || it.contains("按住說話") || it.contains("Holdtotalk", true) }) return Result(false)
        // Ignore transient typing status when deriving the in-memory identity.
        val title = (primaryTitle?.let { listOf(clean(it)) } ?: top)
            .filterNot { it.contains("正在输入") || it.equals("typing…", true) }.joinToString("|")
        if (title.isBlank()) return Result(false)
        val kind = if (top.any(GroupTitle::isGroup)) ChatKind.GROUP else ChatKind.UNKNOWN
        val stableTitle = GroupTitle.identity(title, kind)
        val hash = MessageDigest.getInstance("SHA-256").digest((kind.name + ":" + stableTitle).toByteArray()).joinToString("") { "%02x".format(it) }
        return Result(true, hash, kind = kind)
    }

    /** Detect a wide, uniform filled input field, in either light or dark theme. */
    fun composerBand(pixels: IntArray, width: Int, height: Int, density: Float): IntRange? {
        if (width < 40 || height < 12 || pixels.size != width * height) return null
        fun light(x: Int, y: Int): Int {
            val c = pixels[y * width + x.coerceIn(0, width - 1)]
            return (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10
        }
        fun median(values: List<Int>) = values.sorted()[values.size / 2]
        val valid = BooleanArray(height)
        for (y in 0 until height) {
            val inside = (20..68 step 4).map { light(width * it / 100, y) }
            val center = median(inside)
            val outside = listOf(2, 6, 93, 98).map { light(width * it / 100, y) }
            val background = median(outside)
            valid[y] = inside.count { abs(it - center) <= 12 } >= inside.size - 2 && abs(center - background) >= 8
        }
        val minHeight = (18 * density).toInt().coerceAtLeast(5)
        val maxGap = (3 * density).toInt().coerceAtLeast(1)
        var start = -1; var last = -1; var best: IntRange? = null
        for (y in 0..height) {
            if (y < height && valid[y]) { if (start < 0) start = y; last = y }
            if (start >= 0 && (y == height || y - last > maxGap)) {
                if (last - start + 1 >= minHeight && (best == null || last - start > best.last - best.first)) best = start..last
                start = -1
            }
        }
        return best
    }
}

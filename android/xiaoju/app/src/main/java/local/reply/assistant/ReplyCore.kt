package local.reply.assistant

import org.json.JSONObject
import java.security.MessageDigest

data class ReplySuggestion(val topic: String, val text: String)

enum class FailureKind(val message: String) {
    SERVICE_CONFIG("小句服务尚未开放连接。可查看账号与用量；本地联调需先启动电脑上的服务。"),
    SERVICE_CONSENT("请先在账号与用量中了解并同意小句服务的数据处理方式。"),
    SERVICE_AUTH("小句账号需要重新连接或登录，请打开账号与用量。"),
    SERVICE_LOGIN("账号或密码不正确，请重新输入。"),
    SERVICE_PASSWORD("账号需为 3–32 位英文、数字或下划线，密码需为 10–128 位。"),
    SERVICE_ACCOUNT("账号名称暂不可用，或当前试用已绑定账号。请更换名称或登录。"),
    SERVICE_QUOTA("试用或会员额度已用完，请打开账号与用量查看。"),
    SERVICE_BUSY("小句服务暂时繁忙或达到调用上限，请稍后再试。"),
    SERVICE_RESULT("这次请求已处理或仍在处理中，请先刷新用量，再决定是否重新生成。"),
    SERVICE_TIMEOUT("小句服务请求超时，请先刷新用量，确认这次请求是否已经完成。"),
    SERVICE_FORMAT("小句服务返回的内容暂时无法使用，请稍后再试。"),
    SERVICE_PAYMENT("会员购买暂不可用，请先刷新订单核对状态，稍后再试。"),
    SERVICE_PAYMENT_PENDING("有订单或退款正在处理中，请到会员与订单中核对；待审核退款可先撤回。"),
    SERVICE_TERMS("会员信息或条款已更新，请刷新后重新确认。"),
    SERVICE_RECOVERY("账号或恢复码不正确。请使用已保存的恢复码；重设后请保存新的恢复码。"),
    PROFILE("个人资料暂时无法使用，请在“个人资料”中重新保存或关闭使用。"),
    INSTRUCTION("调整方向请控制在 1000 字内，并移除无法显示的控制字符。"),
    CONFIG("请先保存 API Key 和支持图片输入的豆包模型 ID。"),
    REQUEST("模型未接受请求，请检查模型／接入点 ID、图片理解权限和账户区域。"),
    MODEL_NOT_OPEN("当前账号尚未开通这个模型。请在火山方舟北京区域的“开通管理”启用对应的图片理解模型，再回来重试。"),
    AUTH("接口授权失败，请检查 API Key、模型权限和所属项目。"),
    RATE_LIMIT("调用太频繁或额度不足，请检查账户额度，稍后手动重试。"),
    TIMEOUT("生成超过 25 秒，请检查网络或换用更快的视觉模型后重试。"),
    NETWORK("网络连接失败，请确认手机联网后重试。"),
    SERVER("模型服务暂时不可用，请稍后手动重试。"),
    FORMAT("未能取得完整的三条回复，请换一批或检查模型是否支持图片理解。"),
    CONTEXT("画面里的对话不足以判断怎么接话，请调整到最近的聊天内容再试。"),
    CAPTURE("无法截取这个窗口，请返回已添加应用的文字聊天页重试；受系统保护的页面无法截图。"),
    CHANGED("聊天对象或可见消息已变化，请重新读取聊天再生成。"),
    FILL("未能确认填入结果，请先检查输入框。也可以复制这条回复后手动粘贴。"),
    CANCELED("已取消。")
}

class ReplyFailure(val kind: FailureKind, val safeDetail: String? = null) :
    Exception(kind.message + (safeDetail?.let { "\n\n$it" } ?: ""))

object ReplyCodec {
    fun parse(content: String): List<ReplySuggestion> {
        try {
            val trimmed = content.trim()
            val body = if (trimmed.startsWith("```json") && trimmed.endsWith("```")) {
                trimmed.removePrefix("```json").removeSuffix("```").trim()
            } else trimmed
            val json = JSONObject(body)
            if (json.optBoolean("needs_more_context", false)) throw ReplyFailure(FailureKind.CONTEXT)
            val array = json.getJSONArray("replies")
            if (array.length() != 3) throw ReplyFailure(FailureKind.FORMAT)
            val suggestions = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val topic = item.getString("topic").trim()
                if (topic.length !in 2..24 || topic.any { it.code < 32 }) throw ReplyFailure(FailureKind.FORMAT)
                val text = item.getString("text").trim()
                if (text.isBlank() || text.length > 280 || text.any { it.code < 32 && it != '\n' && it != '\t' })
                    throw ReplyFailure(FailureKind.FORMAT)
                ReplySuggestion(topic, text)
            }
            if (suggestions.map { it.topic }.toSet().size != 3) throw ReplyFailure(FailureKind.FORMAT)
            if (suggestions.map { it.text }.toSet().size != 3) throw ReplyFailure(FailureKind.FORMAT)
            return suggestions
        } catch (failure: ReplyFailure) { throw failure }
        catch (_: Exception) { throw ReplyFailure(FailureKind.FORMAT) }
    }
}

/** Owns a single capture / API operation. Late callbacks cannot revive a closed panel. */
class RequestGate {
    private var next = 0L
    private var active: Long? = null
    @Synchronized fun begin(): Long? = if (active != null) null else (++next).also { active = it }
    @Synchronized fun current(token: Long): Boolean = active == token
    @Synchronized fun finish(token: Long): Boolean = if (active == token) { active = null; true } else false
    @Synchronized fun cancel() { active = null; next++ }
    @Synchronized fun busy(): Boolean = active != null
}

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = (right - left).coerceAtLeast(0)
    val height get() = (bottom - top).coerceAtLeast(0)
    val area get() = width.toLong() * height
    fun contains(other: Box) = other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom
}

/** Unmeasured selections always require review, even when the user enabled the shortcut. */
object CropReviewPolicy {
    fun canSkip(requested: Boolean, automatic: Boolean, app: ChatApp, scene: DetectedChat?, window: Box, keyboardTop: Int?): Boolean {
        if (!requested || !automatic || scene?.contactKey.isNullOrBlank()) return false
        val method = when (app) { ChatApp.WECHAT -> "local_vision"; ChatApp.QQ -> "nodes"; else -> return false }
        if (scene?.method != method) return false
        val area = scene.crop ?: return false
        if (!window.contains(area) || area.width < 100 || area.height < 100 ||
            area.top <= window.top || area.bottom >= window.bottom) return false
        return keyboardTop == null || (keyboardTop in (window.top + 1)..window.bottom && area.bottom < keyboardTop)
    }
}

/** Proposes measured or conservative selections; CropReviewPolicy controls skipping review. */
object CompatibilityCrop {
    fun fromWindow(width: Int, height: Int, window: Box, area: Box): Box {
        require(window.width > 0 && window.height > 0 && window.contains(area))
        val sx = width.toFloat() / window.width
        val sy = height.toFloat() / window.height
        return Box(((area.left - window.left) * sx).toInt(), ((area.top - window.top) * sy).toInt(),
            ((area.right - window.left) * sx).toInt(), ((area.bottom - window.top) * sy).toInt())
    }
    fun initial(width: Int, height: Int, window: Box, density: Float, keyboardTop: Int?): Box {
        require(width >= 100 && height >= 200 && window.height > 0)
        val scale = height.toFloat() / window.height
        val top = (112 * density * scale).toInt().coerceIn(0, height / 3)
        val availableBottom = if (keyboardTop != null) {
            if (keyboardTop > window.top + window.height / 3) keyboardTop - window.top - (88 * density).toInt()
            else window.height / 2
        } else window.height - (112 * density).toInt()
        val bottom = (availableBottom * scale).toInt().coerceIn(top + 100, height)
        return Box(0, top, width, bottom)
    }
    fun selected(width: Int, height: Int, top: Float, bottom: Float): Box {
        require(width >= 100 && height >= 200)
        val first = (height * top.coerceIn(0f, 1f)).toInt().coerceIn(0, height - 100)
        val last = (height * bottom.coerceIn(0f, 1f)).toInt().coerceIn(first + 100, height)
        return Box(0, first, width, last)
    }
}

data class UiElement(
    val index: Int, val parent: Int, val bounds: Box,
    val text: String = "", val description: String = "", val widget: String = "",
    val viewId: String = "", val editable: Boolean = false, val scrollable: Boolean = false,
    val visible: Boolean = true
)

data class ChatIdentity(val title: String, val messageHash: String, val kind: ChatKind = ChatKind.PRIVATE)
data class ChatPage(val identity: ChatIdentity, val windowId: Int, val windowBounds: Box,
                    val crop: Box, val input: UiElement, val draft: String, val kind: ChatKind = ChatKind.PRIVATE)

/** Conservative page classifier; WeChat resource IDs deliberately are not version-hardcoded. */
object ChatPageClassifier {
    private val time = Regex("""^(?:\d{1,2}:\d{2}|(?:上午|下午|晚上|凌晨)\s*\d{1,2}:\d{2}|(?:昨天|今天|星期[一二三四五六日天]|\d{1,2}月\d{1,2}日)(?:\s*(?:上午|下午|晚上|凌晨)?\s*\d{1,2}:\d{2})?)$""")
    fun analyze(nodes: List<UiElement>, window: Box, windowId: Int, packageName: String, density: Float): ChatPage? {
        if (packageName.isBlank() || window.width <= 0 || window.height <= 0) return null
        val inputs = nodes.filter { it.visible && it.editable && it.bounds.width > window.width / 5 &&
            it.bounds.top > window.top + window.height * .32 && it.bounds.height > 0 }
        if (inputs.size != 1) return null
        val input = inputs.single()
        val lists = nodes.filter { it.visible && it.bounds.width > window.width * .65 &&
            it.bounds.height > window.height * .18 && it.bounds.top < input.bounds.top &&
            it.bounds.bottom <= input.bounds.top + 40 * density &&
            (it.scrollable || it.widget.contains("ListView") || it.widget.contains("RecyclerView")) }
        val list = lists.maxByOrNull { it.bounds.area } ?: return null
        val headers = nodes.filter { it.visible && !it.editable && it.text.isNotBlank() &&
            it.bounds.height > 0 && it.bounds.bottom <= list.bounds.top + 6 * density &&
            it.bounds.top >= window.top && it.text.length <= 70 &&
            it.text !in setOf("返回", "更多", "聊天信息", "微信", "关闭") && !time.matches(it.text) }
        val titleNode = headers.maxByOrNull { it.bounds.height } ?: return null
        val title = titleNode.text.trim()
        if (title in setOf("群资料", "群设置", "群聊信息", "聊天信息", "群成员", "搜索", "设置")) return null
        val group = GroupTitle.isGroup(title) || nodes.any { it.visible && it.bounds.bottom <= list.bounds.top + 6 * density &&
            listOf("群成员", "群聊信息", "群聊设置", "群资料", "群设置").any(it.description::contains) }
        val kind = if (group) ChatKind.GROUP else ChatKind.UNKNOWN
        val crop = Box(list.bounds.left.coerceAtLeast(window.left),
            maxOf(list.bounds.top, titleNode.bounds.bottom + (2 * density).toInt()),
            list.bounds.right.coerceAtMost(window.right),
            minOf(list.bounds.bottom, input.bounds.top - (2 * density).toInt()))
        if (crop.width < window.width * .6 || crop.height < 100 * density) return null
        val messages = nodes.filter { it.visible && crop.contains(it.bounds) && it.index != list.index }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            .map { it.text.ifBlank { it.description }.trim() }
            .filter { it.isNotBlank() && !time.matches(it) && it !in setOf("以下为新消息", "新消息", "查看更多消息") }
            .takeLast(12)
        val digest = MessageDigest.getInstance("SHA-256").digest(messages.joinToString("\u0000").toByteArray())
            .joinToString("") { "%02x".format(it) }
        return ChatPage(ChatIdentity(GroupTitle.identity(title, kind), digest, kind), windowId, window, crop, input, input.text, kind)
    }
}

object WeChatPageClassifier {
    fun analyze(nodes: List<UiElement>, window: Box, windowId: Int, packageName: String, density: Float): ChatPage? =
        if (packageName == "com.tencent.mm") ChatPageClassifier.analyze(nodes, window, windowId, packageName, density) else null
}

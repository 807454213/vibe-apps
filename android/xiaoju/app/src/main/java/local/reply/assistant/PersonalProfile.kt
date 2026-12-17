package local.reply.assistant

import org.json.JSONObject

/** Optional, user-authored context. Never inferred from a chat or device data. */
data class PersonalProfile(val nickname: String = "", val background: String = "",
    val personality: String = "", val style: String = "", val boundaries: String = "") {
    val hasContent get() = listOf(nickname, background, personality, style, boundaries).any { it.isNotBlank() }
    fun normalized(): PersonalProfile {
        fun clean(value: String, label: String, limit: Int): String {
            val text = value.replace("\r\n", "\n").trim()
            if (text.length > limit || text.any { it.code < 32 && it != '\n' && it != '\t' })
                throw ReplyFailure(FailureKind.PROFILE, "${label}最多 $limit 字，请移除无法显示的控制字符。")
            return text
        }
        return PersonalProfile(clean(nickname, "称呼", 40), clean(background, "身份背景", 240),
            clean(personality, "性格特点", 240), clean(style, "表达偏好", 240), clean(boundaries, "表达边界", 240))
    }
    fun toJson(): String {
        val p = normalized()
        return JSONObject().put("nickname", p.nickname).put("background", p.background)
            .put("personality", p.personality).put("style", p.style).put("boundaries", p.boundaries).toString()
    }
    companion object {
        fun fromJson(value: String): PersonalProfile {
            try {
                val json = JSONObject(value)
                fun field(key: String): String {
                    if (!json.has(key)) return ""
                    return json.get(key) as? String ?: throw ReplyFailure(FailureKind.PROFILE)
                }
                return PersonalProfile(field("nickname"), field("background"), field("personality"),
                    field("style"), field("boundaries")).normalized()
            } catch (failure: ReplyFailure) { throw failure }
            catch (_: Exception) { throw ReplyFailure(FailureKind.PROFILE) }
        }
    }
}

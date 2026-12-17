package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import local.reply.assistant.Ui.add

class PersonalProfileActivity : Activity() {
    private lateinit var settings: AppSettings
    private lateinit var nickname: EditText
    private lateinit var background: EditText
    private lateinit var personality: EditText
    private lateinit var style: EditText
    private lateinit var boundaries: EditText
    private lateinit var useProfile: Switch
    private var original = PersonalProfile()
    private var originalUse = true
    private var leaving = false
    private var exitDialog = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        settings = AppSettings(this)
        original = try { settings.personalProfile() } catch (_: ReplyFailure) {
            toast("暂时无法读取原资料，可以重新填写后保存，或清空资料。"); PersonalProfile()
        }
        val body = Ui.screen(this, "个人资料", "让小句了解你的表达习惯，建议更贴近你。")
        val intro = Ui.card(this).apply { background = Ui.gradient(this@PersonalProfileActivity) }
        val introRow = Ui.row(this)
        introRow.addView(Ui.icon(this, "person", Ui.orange, 32))
        introRow.addView(Ui.text(this, "把表达的底色，留给小句。", 19f, bold = true),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@PersonalProfileActivity, 12) })
        intro.add(introRow)
        intro.add(Ui.text(this, "写一点关于自己的事就好。所有项目都可以留空，也可以随时修改。", 13f, Ui.muted), 12)
        body.add(intro, 16)

        val identity = Ui.card(this)
        identity.add(Ui.section(this, "01  基本背景", "选填"))
        nickname = field(identity, "怎么称呼你", "例如：小林，也可以留空", 40, R.id.profile_nickname, original.nickname, true)
        background = field(identity, "身份与日常", "例如：在读学生，平时喜欢运动和阅读。只写希望 AI 参考的背景。", 240, R.id.profile_background, original.background)
        body.add(identity, 16)

        val expression = Ui.card(this)
        expression.add(Ui.section(this, "02  性格与表达"))
        personality = field(expression, "性格特点", "例如：有点慢热，熟悉之后比较健谈；不太擅长主动结束话题。", 240, R.id.profile_personality, original.personality)
        val presets = listOf("慢热内向", "随和自然", "直接坦诚", "细腻共情")
        presets.chunked(2).forEach { pair ->
            val row = Ui.row(this)
            pair.forEachIndexed { index, value ->
                val chip = Ui.button(this, "+ $value", false) {
                    val old = personality.text.toString().trim()
                    if (value !in old.split(Regex("[，,\\n]")).map { it.trim() }) {
                        personality.setText(if (old.isBlank()) value else "$old，$value")
                        personality.setSelection(personality.length())
                    }
                }.apply { textSize = 12f; minimumHeight = Ui.dp(context, 40); minHeight = 0 }
                row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) leftMargin = Ui.dp(this@PersonalProfileActivity, 8) })
            }
            expression.add(row, 8)
        }
        style = field(expression, "表达偏好", "例如：简短自然，少用感叹号和表情；熟人间可以轻松一点。", 240, R.id.profile_style, original.style)
        body.add(expression, 16)

        val limits = Ui.card(this)
        limits.add(Ui.section(this, "03  表达边界"))
        limits.add(Ui.text(this, "哪些话，不太像你？", 13f, Ui.muted), 8)
        boundaries = field(limits, "不希望出现的表达", "例如：不替我承诺时间；不主动透露个人背景；不说过分亲密的话。", 240, R.id.profile_boundaries, original.boundaries)
        body.add(limits, 16)

        val usage = Ui.card(this)
        useProfile = Switch(this).apply {
            id = R.id.profile_enabled; text = "生成建议时使用"; textSize = 15f; setTextColor(Ui.ink)
            contentDescription = "生成建议时使用个人资料"
            isChecked = if (settings.hasPersonalProfile) settings.usePersonalProfile else true
            minimumHeight = Ui.dp(context, 48)
        }
        originalUse = useProfile.isChecked
        usage.add(useProfile)
        usage.add(Ui.text(this, "资料加密保存在本机。启用后，你主动生成或调整建议时，以上资料会随本次请求提交给已配置的模型。", 13f, Ui.muted), 8)
        usage.add(Ui.text(this, "关闭此开关并保存，可保留资料但不用于生成。“调整方向”只影响当前会话，优先于这里的表达偏好。", 12f, Ui.muted), 10)
        body.add(usage, 16)
        body.add(Ui.button(this, "清空个人资料", false) { clearProfile() }, 16)

        val root = (body.parent as ScrollView).parent as LinearLayout
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            insets
        }
        val footer = Ui.column(this).apply {
            setBackgroundColor(android.graphics.Color.WHITE)
            setPadding(Ui.dp(context, 20), Ui.dp(context, 12), Ui.dp(context, 20), Ui.dp(context, 14))
        }
        footer.add(Ui.button(this, "保存个人资料") { saveProfile() })
        root.addView(footer, LinearLayout.LayoutParams(-1, -2))
        root.requestApplyInsets()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { finish() }
    }
    private fun field(card: LinearLayout, label: String, hint: String, limit: Int, viewId: Int,
                      value: String, single: Boolean = false): EditText {
        val heading = Ui.row(this)
        heading.addView(Ui.text(this, label, 13f, Ui.muted), LinearLayout.LayoutParams(0, -2, 1f))
        val count = Ui.text(this, "${value.length}/$limit", 11f, Ui.muted)
        heading.addView(count)
        card.add(heading, 18)
        val editor = Ui.field(this, label).apply {
            id = viewId; this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or (if (single) 0 else InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            setSingleLine(single); if (!single) { minLines = 2; maxLines = 4; gravity = Gravity.TOP }
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or (if (single) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_NONE)
            filters = arrayOf(InputFilter.LengthFilter(limit))
            setText(value)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, added: Int) { count.text = "${s?.length ?: 0}/$limit" }
                override fun afterTextChanged(s: Editable?) { }
            })
        }
        card.add(editor, 8)
        return editor
    }
    private fun draft() = PersonalProfile(nickname.text.toString(), background.text.toString(), personality.text.toString(),
        style.text.toString(), boundaries.text.toString())
    private fun saveProfile() {
        try {
            val profile = draft().normalized()
            settings.savePersonalProfile(profile, useProfile.isChecked)
            toast(if (!profile.hasContent) "资料已清空。" else if (useProfile.isChecked) "已保存，后续生成会参考你的资料。" else "已保存，暂不用于生成建议。")
            leaving = true; finish()
        } catch (error: Exception) { toast((error as? ReplyFailure)?.message ?: "保存失败，请稍后重试。") }
    }
    private fun clearProfile() {
        AlertDialog.Builder(this).setTitle("清空个人资料？")
            .setMessage("已保存的背景、性格和表达偏好会从本机删除，并停止用于后续生成。")
            .setNegativeButton("保留", null).setPositiveButton("清空") { _, _ ->
                try {
                    settings.clearPersonalProfile()
                    for (field in listOf(nickname, background, personality, style, boundaries)) field.setText("")
                    useProfile.isChecked = false; original = PersonalProfile(); originalUse = false
                    toast("个人资料已清空。")
                } catch (_: Exception) { toast("清空失败，请稍后重试。") }
            }.show()
    }
    override fun finish() {
        if (!leaving && ::boundaries.isInitialized && (draft() != original || useProfile.isChecked != originalUse)) {
            if (exitDialog) return
            exitDialog = true
            AlertDialog.Builder(this).setTitle("保存这次修改？").setMessage("个人资料还有尚未保存的修改。")
                .setPositiveButton("保存并返回") { _, _ -> saveProfile() }
                .setNegativeButton("放弃修改") { _, _ -> leaving = true; finish() }
                .setNeutralButton("继续编辑", null).setOnDismissListener { exitDialog = false }.show()
            return
        }
        super.finish()
    }
    private fun toast(value: String) { Toast.makeText(this, value, Toast.LENGTH_LONG).show() }
}

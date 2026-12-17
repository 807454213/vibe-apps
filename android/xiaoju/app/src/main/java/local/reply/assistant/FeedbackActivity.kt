package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import android.widget.TextView
import local.reply.assistant.Ui.add

class FeedbackActivity : Activity() {
    private lateinit var category: Spinner
    private lateinit var description: EditText
    private lateinit var includeDiagnostic: CheckBox
    private lateinit var validationError: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val body = Ui.screen(this, "问题与建议反馈", "反馈入口：${ReleaseInfo.DEVELOPER} · ${ReleaseInfo.CONTACT}")
        val root = body.parent.parent as LinearLayout
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom)); insets
        }
        val card = Ui.card(this)
        card.add(Ui.text(this, "遇到了什么？", 19f, bold = true))
        category = Spinner(this).apply {
            id = R.id.feedback_category
            adapter = ArrayAdapter(this@FeedbackActivity, android.R.layout.simple_spinner_dropdown_item, FeedbackReport.categories)
            contentDescription = "反馈类型"; minimumHeight = Ui.dp(context, 52)
            setSelection(savedInstanceState?.getInt("category") ?: 0)
        }; card.add(category, 12)
        description = EditText(this).apply {
            id = R.id.feedback_description
            hint = "请描述操作步骤、预期和实际结果。不要填写密钥、真实聊天或他人的个人信息。"
            contentDescription = "反馈描述，最多一千字"; textSize = 15f; setTextColor(Ui.ink); setHintTextColor(Ui.muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = Gravity.TOP; minLines = 6; filters = arrayOf(InputFilter.LengthFilter(1000))
            setPadding(Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12), Ui.dp(context, 12))
            background = Ui.shape(stroke = Ui.line, radius = 12, context = context)
            setText(savedInstanceState?.getString("description") ?: "")
        }; card.add(description, 12)
        validationError = Ui.text(this, "请填写有效的问题描述（最多 1000 字）。", 12f, Ui.orange).apply {
            id = R.id.feedback_error; visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }; card.add(validationError, 8)
        card.add(Ui.text(this, "最多 1000 字；内容不会自动提交。", 12f, Ui.muted), 10)
        includeDiagnostic = CheckBox(this).apply {
            id = R.id.feedback_diagnostics; text = "附上设备与状态摘要（选填）"; textSize = 14f; setTextColor(Ui.ink)
            isChecked = savedInstanceState?.getBoolean("diagnostics") ?: false
            minimumHeight = Ui.dp(context, 48)
        }; card.add(includeDiagnostic, 14)
        card.add(Ui.text(this, "包含版本、厂商型号、Android 版本、权限与功能开关等状态；不附聊天、截图、密钥、模型 ID、个人资料或设备唯一标识。", 12f, Ui.muted), 6)
        body.add(card, 16)
        body.add(Ui.button(this, "预览反馈内容") { preview() }, 20)
        body.add(Ui.text(this, "先核对预览，再选择复制、系统分享或打开 GitHub Issues。发送操作由你完成；公开反馈请勿包含个人信息。", 13f, Ui.muted), 14)
        root.requestApplyInsets()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("category", category.selectedItemPosition)
        outState.putString("description", description.text.toString())
        outState.putBoolean("diagnostics", includeDiagnostic.isChecked)
        super.onSaveInstanceState(outState)
    }
    private fun preview() {
        val report = try {
            FeedbackReport.build(category.selectedItem.toString(), description.text.toString(),
                if (includeDiagnostic.isChecked) DeviceChecks.snapshot(this) else null)
        } catch (_: IllegalArgumentException) { validationError.visibility = View.VISIBLE; return }
        validationError.visibility = View.GONE
        val content = Ui.column(this).apply { setPadding(Ui.dp(context, 20), Ui.dp(context, 10), Ui.dp(context, 20), Ui.dp(context, 12)) }
        content.add(Ui.text(this, "反馈入口：${ReleaseInfo.CONTACT}", 13f, Ui.muted))
        content.add(Ui.text(this, report, 14f).apply { setTextIsSelectable(true) }, 12)
        content.add(Ui.button(this, "复制反馈", false) { DeviceChecks.copy(this, "小句反馈", report) }, 18)
        content.add(Ui.button(this, "打开 GitHub Issues", false) {
            val uri = Uri.parse(ReleaseInfo.CONTACT)
            try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            catch (_: Exception) { Toast.makeText(this, "未找到浏览器，请复制反馈后自行发送。", Toast.LENGTH_LONG).show() }
        }, 10)
        content.add(Ui.button(this, "系统分享", false) {
            try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "分享反馈内容")) }
            catch (_: Exception) { Toast.makeText(this, "系统分享不可用，请复制反馈。", Toast.LENGTH_LONG).show() }
        }, 10)
        AlertDialog.Builder(this).setTitle("确认反馈内容").setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("返回修改", null).show()
    }
}

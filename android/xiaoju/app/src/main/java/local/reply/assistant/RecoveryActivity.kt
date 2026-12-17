package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Bundle
import android.os.PersistableBundle
import android.text.InputType
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import local.reply.assistant.Ui.add
import java.util.concurrent.Executors

object RecoveryDisplay {
    fun show(activity: Activity, value: String) {
        val code = MemberRules.recovery(value)
        val dialog = AlertDialog.Builder(activity).setTitle("请妥善保存恢复码")
            .setMessage("忘记密码时可用它恢复账号。它与密码同样重要，请不要发给别人或客服。此处关闭后不保存明文；知道密码时可重新生成，新码会替换旧码。\n\n" + code.chunked(8).joinToString("-"))
            .setNegativeButton("关闭", null).setPositiveButton("复制恢复码", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val clip = ClipData.newPlainText("小句账号恢复码", code).apply {
                    description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                }
                activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                Toast.makeText(activity, "已复制，请保存在安全位置", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }
}

class RecoveryActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var alive = true
    private var busy = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val settings = AppSettings(this)
        val rotate = intent.getBooleanExtra("rotate", false)
        val body = Ui.screen(this, if(rotate) "更新恢复码" else "找回账号", "用保存的恢复码重设密码，保留原来的额度和订单。")
        val root = body.parent.parent as android.widget.LinearLayout
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); val ime = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom)); insets
        }
        val card = Ui.card(this)
        val username = Ui.field(this, "账号").apply { id = R.id.recovery_username; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; setText(try { ManagedServiceClient(settings).cachedAccount()?.username.orEmpty() } catch(_: Exception) { "" }) }
        val code = Ui.field(this, "已保存的恢复码").apply { id = R.id.recovery_code_input; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        val password = Ui.field(this, if(rotate) "当前密码" else "新密码：10–128 位").apply { id = R.id.recovery_password; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val confirm = Ui.field(this, "再输入一次新密码").apply { id = R.id.recovery_password_confirm; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        if (!rotate) { card.add(username); card.add(code, 10) }
        card.add(password, 10); if(!rotate) card.add(confirm, 10)
        val error = Ui.text(this, "", 13f, Ui.orange); card.add(error, 12)
        val button = Ui.button(this, if(rotate) "生成新的恢复码" else "重设密码并登录", true) {}
        button.setOnClickListener {
            if(busy) return@setOnClickListener
            val name = username.text.toString().trim(); val secret = password.text.toString(); val entered = code.text.toString()
            if(secret.length !in 10..128 || secret.any { it.code < 32 } || (!rotate && (!Regex("[A-Za-z0-9_]{3,32}").matches(name) || secret != confirm.text.toString()))) {
                error.text = "请检查账号和密码；两次输入的新密码需一致。"; return@setOnClickListener
            }
            if(!rotate) try { MemberRules.recovery(entered) } catch(_: Exception) { error.text = FailureKind.SERVICE_RECOVERY.message; return@setOnClickListener }
            if(!settings.serviceConfigured) { error.text = FailureKind.SERVICE_CONFIG.message; return@setOnClickListener }
            ManagedConsent.request(this) {
                busy = true; button.isEnabled = false; error.text = "正在向后台核对…"
                password.setText(""); confirm.setText(""); code.setText("")
                worker.execute {
                    var recovery: String? = null; var failure: String? = null
                    try {
                        val client = ManagedServiceClient(settings)
                        recovery = if(rotate) client.recoveryCode(secret) else client.recover(name, entered, secret).recoveryCode.also { settings.pendingCheckout = "" }
                    } catch(e: Exception) { failure = (e as? ReplyFailure)?.message ?: "网络未确认结果。若已重设，请先尝试用新密码登录，再决定是否重试。" }
                    runOnUiThread {
                        if(!alive) return@runOnUiThread
                        busy = false; button.isEnabled = true
                        error.text = failure ?: if(rotate) "恢复码已更新，旧码已失效。" else "密码已重设并登录，旧会话与旧恢复码已失效。"
                        recovery?.let { RecoveryDisplay.show(this, it) }
                    }
                }
            }
        }
        card.add(button, 14)
        card.add(Ui.text(this, if(rotate) "生成后请立即保存。后台仅保留恢复码摘要，无法查询原码。" else "需要原账号和已保存的恢复码。没有恢复码时，请联系开发者核验；不要向任何人提供密码或恢复码。", 13f, Ui.muted), 12)
        body.add(card, 18)
        body.add(Ui.nav(this, "联系开发者", "自行预览反馈后复制或分享", "person") { startActivity(android.content.Intent(this, FeedbackActivity::class.java)) }, 14)
    }
    override fun onDestroy() { alive = false; worker.shutdownNow(); super.onDestroy() }
}

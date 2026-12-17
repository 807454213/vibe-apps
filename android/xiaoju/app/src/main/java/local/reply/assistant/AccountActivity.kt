package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import local.reply.assistant.Ui.add
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object ManagedConsent {
    fun request(activity: Activity, accepted: () -> Unit) {
        val settings = AppSettings(activity)
        if (settings.serviceConsent) { accepted(); return }
        AlertDialog.Builder(activity).setTitle("使用小句统一服务")
            .setMessage("无需填写模型密钥。你主动生成时，确认的截图、本次调整及启用资料经小句后台转交模型。后台不将这些原文写入数据库，候选在内存约 5 分钟内可重取。\n\n后台保存账号、密码与恢复码摘要、会话摘要、用量和请求状态；付款开放后保存最少订单、退款及条款版本记录。手机加密保存会话和待确认订单。恢复码只展示给你，后台无法查询原码。\n\n可注销服务账号，进行中生成、付款或退款需先处理。注销后保留不含账号的汇总、原随机安装凭证摘要 90 天以防重复领取试用，以及依法应保留的财务记录；本机资料可分别清空。\n\n${if (BuildConfig.DEBUG) "当前为本地联调，默认使用虚构样例，不代表真实模型效果。服务地址：${BuildConfig.SERVICE_BASE_URL}" else "服务地址：${BuildConfig.SERVICE_BASE_URL.ifBlank { "尚未开放" }}"}\n\n完整说明见数据与隐私；微信支付 SDK 仅在你另行确认付款时调用。")
            .setNegativeButton("暂不使用", null).setPositiveButton("同意并继续") { _, _ -> settings.serviceConsent = true; accepted() }.show()
    }
}

class AccountActivity : Activity() {
    private lateinit var settings: AppSettings
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private var shown: ServiceAccount? = null
    private var resultText = ""
    private var alive = true
    private var workVersion = 0L
    private var recoveryToShow: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        settings = AppSettings(this)
        shown = try { ManagedServiceClient(settings).cachedAccount() } catch (_: Exception) { null }
        render()
    }
    private fun render() {
        val body = Ui.screen(this, "账号与用量", "少一点配置，直接开始接话。")
        val root = body.parent.parent as LinearLayout
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom)); insets
        }
        val intro = Ui.card(this).apply { background = Ui.gradient(this@AccountActivity) }
        intro.add(Ui.text(this, "你的下一句，小句来准备。", 22f, bold = true))
        intro.add(Ui.text(this, "使用统一服务，无需配置模型或 API Key。先领取试用额度，账号可以稍后保存。", 14f, Ui.muted), 12)
        intro.add(Ui.pill(this, if (settings.usesManagedService) "当前使用小句服务" else "当前使用个人模型", false), 14)
        if (BuildConfig.DEBUG) intro.add(Ui.text(this, "本地联调版 · 默认使用虚构样例\n需要电脑后台运行，并通过 USB 联调连接。", 12f, Ui.orange), 12)
        body.add(intro, 18)
        val state = Ui.card(this)
        state.add(Ui.text(this, shown?.username?.let { "你好，$it" } ?: "先体验，再决定", 19f, bold = true))
        val account = shown
        if (account != null) {
            val until = if (account.memberUntil > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(account.memberUntil * 1000)) else null
            state.add(Ui.text(this, "试用剩余 ${account.trial} 次\n会员额度剩余 ${account.member} 次" + (until?.let { "\n资格到期：$it" } ?: "\n当前没有会员资格"), 16f), 14)
            state.add(Ui.text(this, "${if (account.mock) "本地服务返回虚构样例" else "统一模型服务"} · 页面保留最近结果，请刷新核对当前额度。", 12f, Ui.muted), 10)
        } else state.add(Ui.text(this, if (settings.serviceConfigured) "领取试用后即可查看额度；不需要先注册账号。" else "统一服务尚未开放连接。安装正式服务版本后即可免配模型使用。", 14f, Ui.muted), 12)
        fun action(label: String, primary: Boolean = false, click: () -> Unit) {
            state.add(Ui.button(this, label, primary) { if (!busy) click() }.apply { isEnabled = !busy }, 10)
        }
        action(if (busy) "正在处理…" else if (account == null) "开始免费体验" else "刷新用量", true) {
            consent { runTask { ManagedServiceClient(settings).account() } }
        }
        if (!settings.usesManagedService) action("切换为小句服务") {
            consent { settings.usesManagedService = true; ReplyAccessibilityService.refresh(); render() }
        }
        if (settings.usesManagedService && settings.personalModelConfigured) action("使用已保存的个人模型") {
            settings.usesManagedService = false; ReplyAccessibilityService.refresh(); render()
        }
        if (account?.username == null) action("保存试用账号") { credentialsDialog(false) }
        action("登录已有账号") { credentialsDialog(true) }
        action("找回账号或密码") { startActivity(Intent(this, RecoveryActivity::class.java)) }
        if (account?.username != null) action("退出当前账号") {
            consent { runTask { ManagedServiceClient(settings).logout(); settings.pendingCheckout = ""; shown = null; resultText = "已退出，请登录恢复原账号和额度。"; null } }
        }
        if(account?.username != null) action("重新生成恢复码") { consent { startActivity(Intent(this, RecoveryActivity::class.java).putExtra("rotate", true)) } }
        if (BuildConfig.DEBUG && account != null && settings.usesManagedService) action("联调一组虚构回复") {
            consent {
                runTask {
                    val client = ManagedServiceClient(settings)
                    if (!client.account().mock) throw ReplyFailure(FailureKind.SERVICE_CONFIG)
                    val image = Ui.syntheticScreenshot()
                    val provider = GenerationProvider(settings)
                    val replies = try { provider.execute(provider.newCall(image, emptyList(), "other", ChatKind.UNKNOWN, "本地虚构图片联调", null)) } finally { image.fill(0) }
                    resultText = "虚构样例联调成功，已按服务端规则计 1 次：\n" + replies.joinToString("\n") { "${it.topic}：${it.text}" }
                    client.account()
                }
            }
        }
        if (resultText.isNotBlank()) state.add(Ui.text(this, resultText, 13f, Ui.orange).apply {
            id = R.id.account_result; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 14)
        body.add(state, 16)
        val member = Ui.card(this)
        member.add(Ui.text(this, "会员与订单", 18f, bold = true))
        member.add(Ui.text(this, "在会员页查看是否开放购买、售价、服务条款及订单状态。按月手动购买，不自动扣款。\n\n成功生成一组三条建议计 1 次；换一批和应用调整另计。接口失败会退回预留额度；取消或断网前若后台已成功生成，可能仍会计次，可刷新用量查看。", 13f, Ui.muted), 12)
        member.add(Ui.button(this, "查看会员与订单", false) { if(!busy) consent { startActivity(Intent(this, MembershipActivity::class.java)) } }.apply { isEnabled = !busy }, 12)
        body.add(member, 16)
        body.add(Ui.nav(this, "个人模型设置 · 高级", "开发者或已有模型账号的用户可继续使用", "spark") { startActivity(Intent(this, SettingsActivity::class.java)) }, 18)
        body.add(Ui.nav(this, "数据与隐私说明", "查看服务处理范围、账号与用量数据", "shield") { startActivity(Intent(this, PrivacyActivity::class.java)) }, 10)
        if (account != null) body.add(Ui.button(this, "注销当前服务账号", false) { deleteDialog(account) }.apply { isEnabled = !busy }, 16)
        root.requestApplyInsets()
    }
    private fun consent(action: () -> Unit) {
        if (!settings.serviceConfigured) { resultText = FailureKind.SERVICE_CONFIG.message; render(); return }
        ManagedConsent.request(this, action)
    }
    private fun credentialsDialog(login: Boolean) {
        consent {
            val form = Ui.column(this).apply { setPadding(Ui.dp(context, 22), 0, Ui.dp(context, 22), 0) }
            val username = Ui.field(this, "账号：3–32 位英文、数字或下划线").apply { id = R.id.account_username; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; isSaveEnabled = false }
            val password = Ui.field(this, "密码：10–128 位").apply { id = R.id.account_password; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; isSaveEnabled = false }
            form.add(username, 14); form.add(password, 10)
            val error = Ui.text(this, "", 12f, Ui.orange); form.add(error, 8)
            val dialog = AlertDialog.Builder(this).setTitle(if (login) "登录小句账号" else "保存试用账号").setView(form)
                .setNegativeButton("取消", null).setPositiveButton(if (login) "登录" else "保存", null).create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnShowListener {
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val name = username.text.toString().trim(); val secret = password.text.toString()
                    if (!Regex("[A-Za-z0-9_]{3,32}").matches(name) || secret.length !in 10..128 || secret.any { it.code < 32 }) {
                        error.text = FailureKind.SERVICE_PASSWORD.message; return@setOnClickListener
                    }
                    password.setText(""); dialog.dismiss()
                    runTask {
                        val client = ManagedServiceClient(settings)
                        if(login) client.login(name, secret).also { settings.pendingCheckout = "" }
                        else client.registerAccess(name, secret).also { recoveryToShow = it.recoveryCode }.account
                    }
                }
            }; dialog.show()
        }
    }
    private fun deleteDialog(account: ServiceAccount) {
        val password = Ui.field(this, "请输入账号密码确认注销").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; isSaveEnabled = false }
        val dialog = AlertDialog.Builder(this).setTitle("注销当前服务账号？")
            .setMessage("删除后台账号、会话、恢复码摘要和个人用量明细，当前资格失效。本机资料和模型凭证保留。进行中的生成、付款或退款需先处理；原安装凭证摘要保留 90 天防重复领取试用，不含硬件 ID。无账号汇总及依法应保留的最少财务记录继续保留。")
            .setNegativeButton("取消", null).setPositiveButton("注销", null)
        if (account.username != null) dialog.setView(password)
        val shownDialog = dialog.create()
        shownDialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        shownDialog.setOnShowListener {
            shownDialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            shownDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val secret = password.text.toString(); password.setText(""); shownDialog.dismiss()
                runTask { ManagedServiceClient(settings).delete(secret); shown = null; resultText = "服务账号已注销，本机个人资料和个人模型配置保留。"; null }
            }
        }; shownDialog.show()
    }
    private fun runTask(action: () -> ServiceAccount?) {
        if (busy) return
        busy = true; resultText = ""; render()
        val version = ++workVersion
        worker.execute {
            var account: ServiceAccount? = null; var failure: String? = null
            try { account = action() } catch (error: Exception) { failure = (error as? ReplyFailure)?.message ?: FailureKind.NETWORK.message }
            runOnUiThread {
                if (!alive || version != workVersion) return@runOnUiThread
                if (failure == null) { shown = account; if (resultText.isBlank()) resultText = "已从服务端更新。" } else resultText = failure!!
                busy = false; render()
                if(failure == null) recoveryToShow?.let { recoveryToShow = null; RecoveryDisplay.show(this, it) }
            }
        }
    }
    override fun onDestroy() { alive = false; workVersion++; worker.shutdownNow(); super.onDestroy() }
}

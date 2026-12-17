package local.reply.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.window.OnBackInvokedDispatcher
import local.reply.assistant.Ui.add

class OnboardingActivity : Activity() {
    private var step = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        step = savedInstanceState?.getInt("step") ?: 0
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (step > 0) { step--; render() } else complete()
        }
    }
    override fun onResume() { super.onResume(); render() }
    override fun onSaveInstanceState(outState: Bundle) { outState.putInt("step", step); super.onSaveInstanceState(outState) }
    private fun render() {
        val body = Ui.screen(this, "开始使用小句", "${step + 1} / 3 · 随时可以稍后配置")
        val hero = Ui.card(this).apply { background = Ui.gradient(this@OnboardingActivity) }
        val titles = listOf("先试试，下一句怎么接。", "直接开始，更像你的表达。", "确认范围，再开启助手。")
        hero.add(Ui.text(this, titles[step], 23f, bold = true))
        val detail = when (step) {
            0 -> "三个不同的接话方向，点选尝试填入，最后由你检查并发送。先用本地演示熟悉操作，不需要模型密钥或无障碍权限。"
            1 -> "小句统一提供接话服务，不需要填写模型或 API Key。可以先试用，再保存账号。个人资料选填，启用后会随你主动发起的生成请求提交。"
            else -> "自动入口需要无障碍服务；微信本机识别另需单独同意。默认确认截图选区后生成。先查看权限自检，再从首页启用助手。"
        }
        hero.add(Ui.text(this, detail, 14f, Ui.muted), 15); body.add(hero, 20)
        when (step) {
            0 -> body.add(Ui.button(this, "体验本地演示") { startActivity(Intent(this, DemoActivity::class.java)) }, 20)
            1 -> {
                body.add(Ui.nav(this, "账号与用量", "无需配置模型，查看试用与会员额度", "person") { startActivity(Intent(this, AccountActivity::class.java)) }, 18)
                body.add(Ui.nav(this, "个人资料 · 选填", "背景、性格与表达偏好，可停用或清空", "person") { startActivity(Intent(this, PersonalProfileActivity::class.java)) }, 10)
            }
            else -> {
                body.add(Ui.nav(this, "权限与环境自检", "查看真实连接状态和可用设置入口", "shield") { startActivity(Intent(this, PermissionCheckActivity::class.java)) }, 18)
                body.add(Ui.nav(this, "数据与隐私说明", "了解读取、上传、保存和撤回方式", "book") { startActivity(Intent(this, PrivacyActivity::class.java)) }, 10)
            }
        }
        body.add(Ui.button(this, if (step < 2) "下一步" else "完成引导，返回首页") { if (step < 2) { step++; render() } else complete() }, 24)
        if (step > 0) body.add(Ui.button(this, "上一步", false) { step--; render() }, 10)
        body.add(Ui.button(this, "稍后配置", false) { complete() }, 10)
        body.add(Ui.text(this, "完成引导仅记录已看过介绍，不会开启系统权限或自动调用模型。", 12f, Ui.muted), 16)
    }
    private fun complete() { AppSettings(this).onboardingSeen = true; finish() }
    override fun finish() { AppSettings(this).onboardingSeen = true; super.finish() }
}

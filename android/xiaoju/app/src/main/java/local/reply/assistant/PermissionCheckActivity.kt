package local.reply.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import local.reply.assistant.Ui.add

class PermissionCheckActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var shown: DiagnosticSnapshot? = null
    private var page: ScrollView? = null
    private val watcher = object : Runnable {
        override fun run() { val state = DeviceChecks.snapshot(this@PermissionCheckActivity); if (state != shown) render(state); main.postDelayed(this, 1000) }
    }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }
    override fun onResume() { super.onResume(); render(DeviceChecks.snapshot(this)); main.postDelayed(watcher, 1000) }
    override fun onPause() { main.removeCallbacks(watcher); super.onPause() }
    private fun render(state: DiagnosticSnapshot) {
        val scroll = page?.scrollY ?: 0
        shown = state
        val body = Ui.screen(this, "权限与环境自检", "本机检查，不截图、不读取草稿、不调用模型。")
        page = body.parent as ScrollView
        fun row(title: String, detail: String, good: Boolean, action: String, click: () -> Unit) {
            val card = Ui.card(this)
            val heading = Ui.row(this)
            heading.addView(Ui.text(this, title, 16f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(Ui.pill(this, if (good) "已就绪" else "待处理", good)); card.add(heading)
            card.add(Ui.text(this, detail, 13f, Ui.muted), 10)
            card.add(Ui.button(this, action, false, click), 12); body.add(card, 14)
        }
        row("无障碍系统开关", if (state.accessibilityGranted) "系统已允许小句无障碍服务。" else "在系统无障碍设置中找到小句，按系统提示手动开启。", state.accessibilityGranted, "打开无障碍设置") {
            DeviceChecks.open(this, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        row("服务实际连接", if (state.serviceConnected) "小句已收到系统服务连接。连接状态与系统开关分别检查。" else "服务尚未连接；若系统开关已开，请检查后台限制，必要时在系统中关闭后重新开启小句服务。", state.serviceConnected, "查看应用信息") { DeviceChecks.appInfo(this) }
        row("助手与读取范围", if (state.assistantEnabled && state.consent) "助手已启用，已确认读取范围。" else "从首页阅读使用范围并启用助手；系统权限仍需手动开启。", state.assistantEnabled && state.consent, "返回首页") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
        val managed = AppSettings(this).usesManagedService
        row(if (managed) "小句统一服务" else "个人模型", if (managed) "统一服务无需填写模型凭证。此项只检查安装版本是否提供服务地址，不代表后台已连接或仍有额度。" else "个人模型配置是否保存，不代表接口测试已经成功。", state.modelConfigured, if (managed) "账号与用量" else "打开个人模型设置") { startActivity(Intent(this, if (managed) AccountActivity::class.java else SettingsActivity::class.java)) }
        row("使用范围", "已选择 ${state.selectedApps} 个应用，可在应用管理中随时调整。", state.selectedApps > 0, "打开应用管理") { startActivity(Intent(this, AppManagementActivity::class.java)) }
        row("网络状态", if (state.networkValidated) "系统已验证网络可联网；没有访问模型接口。" else "系统暂未验证网络可用，检查 Wi-Fi、移动网络或联网限制。", state.networkValidated, "打开网络设置") { DeviceChecks.open(this, Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
        row("系统电池优化", if (state.batteryExempt) "已获得系统电池优化豁免。厂商后台自启动仍需另外确认。" else "系统电池优化仍可能限制后台。厂商的省电策略和自启动请在应用信息中手动确认。", state.batteryExempt, "查看电池优化设置") { DeviceChecks.open(this, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        val optional = Ui.card(this)
        optional.add(Ui.section(this, "当前使用方式"))
        optional.add(Ui.text(this, "微信本机识别：${if (state.localVision) "已启用" else "未启用，可使用手动入口"}\n截图提交：${if (state.skipCropReview) "微信 / QQ 跳过选区确认" else "逐次确认选区"}\n点选建议：${if (state.directFill) "优先填入" else "只复制"}", 13f, Ui.muted), 12)
        optional.add(Ui.text(this, "这些是可选偏好，未开启不代表发生故障。", 12f, Ui.muted), 10); body.add(optional, 14)
        body.add(Ui.button(this, "复制检查摘要", false) { DeviceChecks.copy(this, "小句检查摘要", DeviceChecks.snapshot(this).text()) }, 18)
        body.add(Ui.nav(this, "查看兼容性范围", "已验证内容与仍待覆盖的场景", "book") { startActivity(Intent(this, CompatibilityInfoActivity::class.java)) }, 14)
        page?.let { current -> current.post { if (page === current) current.scrollTo(0, scroll) } }
    }
}

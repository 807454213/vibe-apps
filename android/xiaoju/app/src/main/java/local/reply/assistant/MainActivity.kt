package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import local.reply.assistant.Ui.add

class MainActivity : Activity() {
    private lateinit var settings: AppSettings
    private val main = Handler(Looper.getMainLooper())
    private var page: ScrollView? = null
    private data class HomeState(val readiness: AssistantReadiness, val permission: Boolean,
        val connected: Boolean, val configured: Boolean, val appCount: Int)
    private var renderedState: HomeState? = null
    private val stateWatch = object : Runnable {
        override fun run() {
            if (homeState() != renderedState) render()
            main.postDelayed(this, 600)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); settings = AppSettings(this) }
    override fun onResume() {
        super.onResume()
        if (!settings.onboardingSeen) { startActivity(Intent(this, OnboardingActivity::class.java)); return }
        render(); main.postDelayed(stateWatch, 600)
    }
    override fun onPause() { main.removeCallbacks(stateWatch); super.onPause() }
    private fun homeState(): HomeState {
        val permission = accessibilityEnabled()
        val connected = ReplyAccessibilityService.isConnected()
        val configured = settings.configured
        val appCount = settings.enabledChatPackages.size
        val readiness = AssistantReadiness.evaluate(settings.enabled, settings.consent, permission,
            connected, configured, appCount > 0).let { if (it == AssistantReadiness.MODEL && settings.usesManagedService) AssistantReadiness.SERVICE else it }
        return HomeState(readiness, permission, connected, configured, appCount)
    }
    private fun readiness() = homeState().readiness
    private fun primaryAction() {
        when (readiness()) {
            AssistantReadiness.PAUSED, AssistantReadiness.CONSENT -> enable()
            AssistantReadiness.PERMISSION, AssistantReadiness.DISCONNECTED -> permissionGuide()
            AssistantReadiness.MODEL -> startActivity(Intent(this, SettingsActivity::class.java))
            AssistantReadiness.SERVICE -> startActivity(Intent(this, AccountActivity::class.java))
            AssistantReadiness.APPS -> startActivity(Intent(this, AppManagementActivity::class.java))
            AssistantReadiness.READY -> openApps()
        }
    }
    private fun render() {
        val scrollY = page?.scrollY ?: 0
        val body = Ui.screen(this, getString(R.string.app_name), "")
        page = body.parent as ScrollView
        val state = homeState()
        val permission = state.permission
        val connected = state.connected
        val status = state.readiness
        renderedState = state
        val ready = status == AssistantReadiness.READY
        val hero = Ui.card(this).apply {
            background = Ui.gradient(this@MainActivity)
            setPadding(Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 22))
        }
        val heroTop = Ui.row(this)
        heroTop.addView(Ui.pill(this, status.title, ready))
        heroTop.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))
        heroTop.addView(Ui.icon(this, "spark", Ui.orange, 27))
        hero.add(heroTop)
        hero.add(Ui.text(this, "下一句，轻松接住。", 27f, bold = true), 20)
        hero.add(Ui.text(this, status.detail, 14f, Ui.muted), 12)
        val actions = Ui.row(this)
        val primary = Ui.button(this, status.primary) { primaryAction() }
        actions.addView(primary, LinearLayout.LayoutParams(0, -2, 1f))
        val secondary = Ui.button(this, if (settings.enabled) "暂停助手" else "先体验一下", false) {
            if (settings.enabled) { settings.enabled = false; ReplyAccessibilityService.refresh(); render() }
            else startActivity(Intent(this, DemoActivity::class.java))
        }
        actions.addView(secondary, LinearLayout.LayoutParams(0, -2, .7f).apply { leftMargin = Ui.dp(this@MainActivity, 10) })
        hero.add(actions, 22)
        body.add(hero)
        val states = Ui.row(this)
        val labels = listOf((if (settings.usesManagedService) "免配模型" else "个人模型${if (state.configured) "已配置" else "待配置"}") to state.configured,
            (if (!permission) "权限待开启" else if (!connected) "服务未连接" else "服务已连接") to (permission && connected),
            "${state.appCount} 个应用" to (state.appCount > 0))
        labels.forEachIndexed { index, (label, good) ->
            val chip = Ui.pill(this, label, good).apply { gravity = android.view.Gravity.CENTER }
            states.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) leftMargin = Ui.dp(this@MainActivity, 8) })
        }
        body.add(states, 14)
        body.add(Ui.section(this, "更懂你的表达", "选填"), 24)
        val profile = Ui.card(this).apply { setPadding(0, 0, 0, 0); clipToOutline = true }
        profile.add(Ui.nav(this, "个人资料", if (settings.hasPersonalProfile)
            if (settings.usePersonalProfile) "背景、性格和表达偏好 · 已启用" else "资料已保存 · 暂不用于生成"
            else "补充你的背景、性格和表达习惯", "person") {
            startActivity(Intent(this, PersonalProfileActivity::class.java))
        })
        body.add(profile, 10)
        body.add(Ui.section(this, "为你准备好了", "按需配置，随时调整"), 27)
        val setup = Ui.card(this).apply { setPadding(0, 0, 0, 0); clipToOutline = true }
        setup.add(Ui.nav(this, "应用管理", "已启用 ${state.appCount} 个应用，自由选择使用范围", "grid") { startActivity(Intent(this, AppManagementActivity::class.java)) })
        setup.addView(Ui.divider(this))
        setup.add(Ui.nav(this, "账号与用量", if (settings.usesManagedService) "小句统一服务 · 查看试用与会员额度" else "当前使用个人模型 · 可切换小句服务", "person") { startActivity(Intent(this, AccountActivity::class.java)) })
        setup.addView(Ui.divider(this))
        setup.add(Ui.nav(this, "权限与环境自检", if (!permission) "开启悬浮入口，检查后台运行" else if (!connected) "系统开关已开启，服务尚未连接" else "服务已连接，查看运行环境", "shield") { permissionGuide() })
        body.add(setup, 12)
        body.add(Ui.nav(this, "高级设置", "截图确认、悬浮按钮与使用方式", "sliders") { startActivity(Intent(this, AdvancedSettingsActivity::class.java)) }, 20)
        body.add(Ui.nav(this, "先体验一下 · 本地演示", "试试三个接话方向，不会调用模型", "book") { startActivity(Intent(this, DemoActivity::class.java)) }, 20)
        body.add(Ui.nav(this, "使用说明与隐私", "使用引导、隐私说明、问题反馈与版本信息", "book") { help() }, 12)
        body.add(Ui.text(this, "AI 帮你接话，发送始终由你决定。\n${ReleaseInfo.version(this)} · ${ReleaseInfo.STAGE}", 11f, Ui.muted).apply { gravity = android.view.Gravity.CENTER }, 14)
        page?.let { current -> current.post { if (page === current) current.scrollTo(0, scrollY) } }
    }
    private fun openApps() {
        val apps = settings.enabledChatPackages.map { ChatApp(it, appLabel(it)) }.sortedBy { it.label }
        if (apps.isEmpty()) { startActivity(Intent(this, AppManagementActivity::class.java)); return }
        AlertDialog.Builder(this).setTitle("打开聊天应用").setItems(apps.map { it.label }.toTypedArray()) { _, which ->
            val app = apps[which]
            val intent = packageManager.getLaunchIntentForPackage(app.packageName)
            if (intent != null) startActivity(intent) else toast("没有找到${app.label}，请先安装。")
        }.setNegativeButton("返回", null).show()
    }
    private fun appLabel(name: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, PackageManager.ApplicationInfoFlags.of(0))).toString()
    } catch (_: Exception) { name }
    private fun enable() {
        if (!settings.consent) {
            ConsentScreens.request(this) { settings.consent = true; if (settings.usesManagedService) settings.serviceConsent = true; enable() }
            return
        }
        if (settings.usesManagedService && !settings.serviceConsent) { ManagedConsent.request(this) { enable() }; return }
        settings.enabled = true
        ReplyAccessibilityService.refresh(); render()
        if (!accessibilityEnabled()) permissionGuide() else {
            toast(readiness().detail)
        }
    }
    private fun permissionGuide() { startActivity(Intent(this, PermissionCheckActivity::class.java)) }
    private fun help() { startActivity(Intent(this, SupportCenterActivity::class.java)) }
    private fun accessibilityEnabled() = DeviceChecks.accessibilityEnabled(this)
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
}

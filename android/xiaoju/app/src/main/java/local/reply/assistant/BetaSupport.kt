package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast

object ReleaseInfo {
    const val DEVELOPER = "807454213"
    const val CONTACT = "https://github.com/807454213/vibe-apps/issues"
    const val PRIVACY_DATE = "2026-10-30"
    const val STAGE = "上线准备版"
    fun version(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "未知"
}

/** Fixed, non-content fields only. No key, model ID, app list, draft or personal profile. */
data class DiagnosticSnapshot(val version: String, val manufacturer: String, val model: String, val api: Int,
    val assistantEnabled: Boolean, val consent: Boolean, val accessibilityGranted: Boolean,
    val serviceConnected: Boolean, val modelConfigured: Boolean, val selectedApps: Int,
    val networkValidated: Boolean, val batteryExempt: Boolean, val localVision: Boolean,
    val skipCropReview: Boolean, val directFill: Boolean) {
    fun text(): String = listOf(
        "小句 $version · ${ReleaseInfo.STAGE}", "设备：$manufacturer $model · Android API $api",
        "助手启用：$assistantEnabled；读取范围已确认：$consent",
        "无障碍开关：$accessibilityGranted；服务连接：$serviceConnected",
        "模型已配置：$modelConfigured；选中应用数量：$selectedApps",
        "网络已验证：$networkValidated；系统电池优化豁免：$batteryExempt",
        "微信本机识别：$localVision；跳过选区确认：$skipCropReview；优先填入：$directFill"
    ).joinToString("\n")
}

object FeedbackReport {
    val categories = listOf("使用问题", "自动填入", "识别与悬浮入口", "生成内容不合适", "隐私与数据", "功能建议")
    fun build(category: String, description: String, diagnostic: DiagnosticSnapshot?): String {
        require(category in categories)
        val clean = description.replace("\r\n", "\n").trim()
        require(clean.length <= 1000 && clean.none { it.code < 32 && it != '\n' && it != '\t' })
        require(clean.isNotBlank())
        return "小句反馈\n类型：$category\n\n问题描述：\n$clean" +
            (diagnostic?.let { "\n\n我选择附上的设备与状态摘要：\n${it.text()}" } ?: "")
    }
}

object DeviceChecks {
    fun accessibilityEnabled(context: Context): Boolean {
        val target = ComponentName(context, ReplyAccessibilityService::class.java)
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.any { ComponentName.unflattenFromString(it) == target } == true
    }
    fun snapshot(context: Context): DiagnosticSnapshot {
        val settings = AppSettings(context)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        return DiagnosticSnapshot(ReleaseInfo.version(context), Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT,
            settings.enabled, settings.consent, accessibilityEnabled(context), ReplyAccessibilityService.isConnected(),
            settings.configured, settings.enabledChatPackages.size,
            network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
            settings.localWechatVision && settings.localVisionConsent, settings.skipCropConfirmation, settings.directFill)
    }
    fun open(activity: Activity, intent: Intent) {
        try { activity.startActivity(intent) }
        catch (_: Exception) { Toast.makeText(activity, "系统未提供这个入口，请在系统设置中手动查找。", Toast.LENGTH_LONG).show() }
    }
    fun appInfo(activity: Activity) = open(activity, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
    fun copy(context: Context, label: String, text: String) {
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(context, "已复制，请核对后自行发送。", Toast.LENGTH_SHORT).show()
    }
}

object ConsentScreens {
    fun request(activity: Activity, accepted: () -> Unit) {
        AlertDialog.Builder(activity).setTitle("无障碍功能使用说明")
            .setMessage("小句使用 Android 无障碍服务，在你选中的聊天应用中识别页面结构与聊天标题，显示悬浮入口。你点选建议后，服务会在手机内临时读取当前输入框草稿，并在核对后尝试填入；已有草稿会先询问。\n\n微信本机画面识别另需你单独同意。默认用户主动截图后，确认选区才向已配置模型提交；开启跳过选区确认后，点击 AI 会直接提交自动选区。周期识别画面不会进入模型请求。\n\n服务不会执行发送动作。离开选中应用、锁屏、暂停或撤回同意后停止读取。你可拒绝并继续使用本地演示，也可在系统设置关闭服务。")
            .setNegativeButton("暂不开启", null).setPositiveButton("同意并继续") { _, _ ->
                AlertDialog.Builder(activity).setTitle("数据使用说明")
                    .setMessage("开发者：${ReleaseInfo.DEVELOPER}\n联系：${ReleaseInfo.CONTACT}\n\n" +
                        (if (AppSettings(activity).usesManagedService) "你主动生成时，选中的截图、本次调整方向和已启用个人资料经小句后台转交模型。后台处理账号和用量，截图与资料不入数据库；候选在内存暂存约 5 分钟以防重复调用。账号密码加盐哈希保存，会话凭证在手机加密保存。当前为本地联调，默认虚构样例，未开放付费。服务地址：${BuildConfig.SERVICE_BASE_URL.ifBlank { "尚未开放" }}。" else "你主动生成时，选中的聊天截图、本次调整方向，以及已启用的个人资料直接发送给你配置的火山方舟模型。API Key 仅用于该接口鉴权，调用费用由对应账号承担。") +
                        "\n\n草稿不作为模型字段上传。密钥和个人资料在本机加密保存；个人资料可停用或清空。ML Kit 本机识别 SDK 会发送性能与使用统计，输入画面与识别结果不发给 Google。\n\n完整说明可在首页“使用说明与隐私”查看。")
                    .setNegativeButton("暂不同意", null).setPositiveButton("同意并启用") { _, _ -> accepted() }.show()
            }.show()
    }
}

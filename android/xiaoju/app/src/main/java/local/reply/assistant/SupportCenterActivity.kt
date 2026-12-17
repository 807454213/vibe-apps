package local.reply.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import local.reply.assistant.Ui.add

class SupportCenterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = Ui.screen(this, "使用说明与隐私", "需要时，随时回来看看。")
        val intro = Ui.card(this).apply { background = Ui.gradient(this@SupportCenterActivity) }
        intro.add(Ui.text(this, "AI 帮你接话，发送由你决定。", 21f, bold = true))
        intro.add(Ui.text(this, "在聊天页点 AI → 检查截图选区 → 生成三个方向 → 点选填入 → 自行核对并发送。候选顶部可调整本次方向，个人资料用于长期表达偏好。", 14f, Ui.muted), 12)
        body.add(intro, 18)
        fun entry(title: String, detail: String, glyph: String, target: Class<out Activity>) {
            body.add(Ui.nav(this, title, detail, glyph) { startActivity(Intent(this, target)) }, 12)
        }
        entry("重新查看使用引导", "本地演示、免配服务与必要权限", "book", OnboardingActivity::class.java)
        entry("权限与环境自检", "系统开关、真实连接、网络与后台设置", "shield", PermissionCheckActivity::class.java)
        entry("数据与隐私说明", "读取范围、第三方 SDK、保存与撤回", "shield", PrivacyActivity::class.java)
        entry("问题与建议反馈", "先预览，再自行复制、分享或打开 GitHub Issues", "chat", FeedbackActivity::class.java)
        entry("兼容性与使用边界", "已验证范围、常见问题和待验证项目", "grid", CompatibilityInfoActivity::class.java)
        entry("关于小句", "开发者、版本与发布准备状态", "person", AboutActivity::class.java)
    }
}

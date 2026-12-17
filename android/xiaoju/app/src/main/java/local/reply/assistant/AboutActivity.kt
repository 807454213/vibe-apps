package local.reply.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import local.reply.assistant.Ui.add

class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = Ui.screen(this, "关于小句", "下一句，轻松接住。")
        val card = Ui.card(this).apply { background = Ui.gradient(this@AboutActivity) }
        card.add(Ui.text(this, "小句 ${ReleaseInfo.version(this)}", 24f, bold = true))
        card.add(Ui.text(this, "${ReleaseInfo.STAGE}\n开发者：${ReleaseInfo.DEVELOPER}\n反馈与隐私联系：${ReleaseInfo.CONTACT}", 14f, Ui.muted), 14)
        body.add(card, 18)
        val status = Ui.card(this)
        status.add(Ui.text(this, "发布准备状态", 17f, bold = true))
        status.add(Ui.text(this, "本版为本地联调，统一服务默认使用虚构样例，尚未公开部署或接入支付。APP 备案、适用的生成式 AI 应用登记、模型授权与公示、AI 内容标识、公开隐私政策网址和商店材料仍待核对与办理。\n\n普通用户使用免配模型服务，已有个人模型配置仍可继续使用。当前配置存在不等于接口连接成功，生成内容需自行核对后发送。", 14f, Ui.muted), 12)
        body.add(status, 16)
        body.add(Ui.nav(this, "联系与反馈", "${ReleaseInfo.DEVELOPER} · ${ReleaseInfo.CONTACT}", "chat") { startActivity(Intent(this, FeedbackActivity::class.java)) }, 16)
        body.add(Ui.nav(this, "数据与隐私说明", "查看数据处理与撤回方式", "shield") { startActivity(Intent(this, PrivacyActivity::class.java)) }, 10)
    }
}

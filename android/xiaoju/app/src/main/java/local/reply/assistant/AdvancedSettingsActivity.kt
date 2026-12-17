package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import local.reply.assistant.Ui.add

class AdvancedSettingsActivity : Activity() {
    private lateinit var settings: AppSettings
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); settings = AppSettings(this); render() }
    private fun render() {
        val body = Ui.screen(this, "高级设置", "默认即可使用，按需要调整。")
        body.add(Ui.section(this, "用你喜欢的方式"), 26)
        val preferences = Ui.card(this).apply { setPadding(0, 0, 0, 0); clipToOutline = true }
        preferences.add(Ui.nav(this, "使用方式", modeLabel(), "chat") { chooseMode() })
        preferences.addView(Ui.divider(this))
        preferences.add(Ui.nav(this, "截图选区", if (settings.skipCropConfirmation) "微信 / QQ 跳过确认 · 点 AI 直接生成" else "每次确认后生成", "sliders") {
            // AlertDialog's message occupies the same content slot as its choice list.
            val heading = Ui.column(this).apply { setPadding(Ui.dp(context, 24), Ui.dp(context, 22), Ui.dp(context, 24), Ui.dp(context, 12)) }
            heading.add(Ui.text(this, "截图选区", 20f, bold = true))
            heading.add(Ui.text(this, "跳过确认后，点 AI 即把微信 / QQ 自动识别的聊天区域发给豆包生成。排除标题、输入区和键盘；发送仍由你决定。\n\n其他应用、手动入口或选区异常仍需确认。可随时改回。", 14f, Ui.muted), 12)
            AlertDialog.Builder(this).setCustomTitle(heading)
                .setSingleChoiceItems(arrayOf("每次确认选区", "微信 / QQ 跳过确认"), if (settings.skipCropConfirmation) 1 else 0) { dialog, choice ->
                    settings.skipCropConfirmation = choice == 1; ReplyAccessibilityService.refresh(); dialog.dismiss(); render()
                }.setNegativeButton("返回", null).show()
        })
        preferences.addView(Ui.divider(this))
        preferences.add(Ui.nav(this, "点选建议", if (settings.directFill) "优先填入聊天框 · 长按复制" else "只复制，手动粘贴", "check") {
            AlertDialog.Builder(this).setTitle("点选建议后怎么做")
                .setSingleChoiceItems(arrayOf("优先填入当前聊天框", "只复制，手动粘贴"), if (settings.directFill) 0 else 1) { dialog, choice ->
                    settings.directFill = choice == 0; ReplyAccessibilityService.refresh(); dialog.dismiss(); render()
                }.setNegativeButton("返回", null).show()
        })
        preferences.addView(Ui.divider(this))
        preferences.add(Ui.nav(this, "悬浮按钮", if (settings.bubbleAutoHide) "灰色小条 · 贴边保持收纳" else "灰色 AI · 贴边常显", "sliders") {
            AlertDialog.Builder(this).setTitle("悬浮按钮")
                .setSingleChoiceItems(arrayOf("贴边保持收纳", "贴边常显"), if (settings.bubbleAutoHide) 0 else 1) { dialog, choice ->
                    settings.bubbleAutoHide = choice == 0; ReplyAccessibilityService.refresh(); dialog.dismiss(); render()
                }.setNegativeButton("返回", null).show()
        })
        body.add(preferences, 12)
    }
    private fun modeLabel() = if (!settings.compatibilityMode) "旧自动填入模式" else if (!settings.autoDetectChats) "全部手动入口" else if (settings.localWechatVision && settings.localVisionConsent) "微信 / QQ 自动识别" else "QQ 自动 · 微信手动"
    private fun chooseMode() {
        AlertDialog.Builder(this).setTitle("选择使用方式")
            .setSingleChoiceItems(arrayOf("微信 / QQ 自动识别 · 微信使用本机画面", "QQ 自动 · 微信手动入口", "全部使用手动入口", "旧自动填入模式 · 微信尚未适配"), if (!settings.compatibilityMode) 3 else if (!settings.autoDetectChats) 2 else if (settings.localWechatVision && settings.localVisionConsent) 0 else 1) { dialog, which ->
                dialog.dismiss()
                if (which == 0) { enableLocalVision(); return@setSingleChoiceItems }
                settings.compatibilityMode = which != 3
                settings.autoDetectChats = which == 1
                settings.localWechatVision = false
                ReplyAccessibilityService.refresh(); dialog.dismiss(); render()
            }.setNegativeButton("返回", null).show()
    }
    private fun enableLocalVision() {
        fun activate() {
            settings.localVisionConsent = true; settings.localWechatVision = true
            settings.autoDetectChats = true; settings.compatibilityMode = true
            ReplyAccessibilityService.refresh(); render()
        }
        if (settings.localVisionConsent) { activate(); return }
        AlertDialog.Builder(this).setTitle("允许微信本机画面识别")
            .setMessage("微信不给出可靠的页面控件。开启后，仅当助手已启用、手机解锁且微信在前台时，通常约每 2 秒（页面或键盘切换时会加快）临时截取微信窗口，在手机上分析顶部和底部小块区域，判断标题与输入区；另用正文的低分辨率亮度摘要判断可见内容是否变化，不对正文做文字识别。切走、锁屏或暂停后停止。\n\n识别画面和识别文字只在本机内存处理，不保存、不上传。使用内置 Google ML Kit 中文识别模型，无需 Google Play 服务；其 SDK 可能收集性能与使用统计，图片和识别结果不会发送给 Google。\n\n默认点击 AI 后需确认选区才向豆包上传；若在首页开启“跳过确认”，微信 / QQ 自动识别成功后点击 AI 即直接上传。可以随时在使用方式中关闭。识别可能延迟或误判，粘贴发送前请核对聊天对象。")
            .setNegativeButton("暂不开启", null).setPositiveButton("同意并开启本机识别") { _, _ -> activate() }.show()
    }
}

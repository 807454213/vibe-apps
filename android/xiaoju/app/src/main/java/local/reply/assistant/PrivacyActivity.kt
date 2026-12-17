package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import local.reply.assistant.Ui.add

class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); render() }
    private fun render() {
        val body = Ui.screen(this, "数据与隐私说明", "更新日期：${ReleaseInfo.PRIVACY_DATE} · ${ReleaseInfo.STAGE}")
        fun section(title: String, text: String) {
            val card = Ui.card(this); card.add(Ui.text(this, title, 17f, bold = true))
            card.add(Ui.text(this, text, 14f, Ui.muted), 12); body.add(card, 14)
        }
        section("由谁提供", "开发者：${ReleaseInfo.DEVELOPER}\n隐私及反馈联系：${ReleaseInfo.CONTACT}\n\n本说明适用于当前安装版本。当前提供应用内说明；上架所需的公开隐私政策网址及发布材料仍待准备。")
        section("读取什么，由谁触发", "启用助手并允许无障碍后，小句在你选中的应用中检查前台页面结构、聊天标题和输入框。点选建议时，会在本机临时读取草稿以核对与保护已有内容，不将草稿作为模型请求字段。标题也只用于本机核对。\n\n微信本机识别需另外同意：仅在手机解锁、助手启用且微信在前台时，周期截取窗口，在顶部和底部识别标题与输入区，另用正文亮度摘要判断内容变化，不识别正文文字；切走、锁屏或暂停后停止。\n\n你点击 AI 后截取当前应用窗口；默认由你确认选区再生成。若开启微信 / QQ 跳过确认，点击 AI 会直接提交自动选区。截图可能包含他人信息，请核对并排除无关或敏感内容。")
        section("哪些内容发给服务", "仅在你发起生成、换一批或应用调整时提交选中的截图、本次调整方向和已启用个人资料。\n\n选择小句统一服务时，这些内容先经过小句后台，再交给运营者配置的模型；后台同时验证账号与用量。当前本地联调默认返回明确标注的虚构样例，未开放付费，不调用真实模型。服务地址由安装版本提供，普通用户无需填写模型密钥。\n\n选择个人模型时，内容直接发送到你配置的火山方舟接口（ark.cn-beijing.volces.com），API Key 用于接口鉴权，调用费用由对应账号承担。连接测试只发送内置虚构图片，不带个人资料。模型服务方的保存和使用以其协议及账号设置为准。")
        section("账号与后台保存范围", "试用用随机安装凭证，不读取硬件唯一标识。后台保存账号名、加盐密码哈希和恢复码摘要；恢复码原文只在提供给你的页面暂存，后台不能查询原码。重设密码保留原额度和订单，撤销全部旧会话并更换恢复码。手机加密保存安装凭证、会话和待确认订单，保留最近用量显示。\n\n数据库保存额度、期限、请求编号、载荷摘要、状态和用量，不存截图、资料、调整原文或候选。候选在后台内存约 5 分钟内可重取，后续请求或进程结束清理。生产网关按密钥生成 IP 摘要进行限流，不保存原始 IP。付款开放后保存最少订单、条款版本、退款原因代码、状态及核对时间；不在本工具中保存付款人身份或银行卡号。\n\n可在账号与用量注销账号；进行中的生成、付款或退款需先处理，待审核退款可撤回。注销删除账号、恢复码摘要、会话和个人请求记录；不含账号的每日用量/注册汇总保留，原随机安装凭证摘要保留 90 天防重复领取试用，财务记录解除账号关联后按实际法定义务保留。模型方或主动分享内容按相应规则处理。")
        section("第三方 SDK 与系统组件", "Google ML Kit Text Recognition 中文模型：用于可选的微信本机识别，模型随安装包内置，不需要 Google Play 服务或首次下载。仅在你同意并实际使用本机识别时初始化。输入图片与识别结果在手机处理，不发给 Google；SDK 会发送性能和使用统计，也可能联系 Google 获取修复、模型或硬件信息。\n\n系统网络组件用于访问你配置的模型。邮件及系统分享仅在你主动点击后交给你选择的应用，后续处理适用该应用的规则。小句没有集成广告 SDK。")
        body.add(Ui.button(this, "查看 ML Kit 数据条款", false) { DeviceChecks.open(this, Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.google.com/ml-kit/terms"))) }, 10)
        section("微信支付组件", "腾讯微信 OpenSDK 6.8.40 用于你主动确认后的微信支付与返回。仅在服务已开放、安装版本配置有效 AppID、你同意服务处理并再次确认付款后初始化；当前未配置 AppID 的版本不初始化该 SDK。SDK 按其个人信息处理规则处理完成支付所需的应用、设备和网络信息。本应用不将聊天截图、个人资料、模型密钥或恢复码交给微信支付 SDK。实际付款在微信中完成，是否付款及退款成功以后台验签和查单为准。")
        body.add(Ui.button(this, "微信 OpenSDK 个人信息规则", false) { DeviceChecks.open(this, Intent(Intent.ACTION_VIEW, Uri.parse(WechatPayment.PRIVACY_URL))) }, 10)
        section("保存在手机的内容", "API Key 与个人资料经 Android Keystore 支持的 AES-GCM 加密保存在应用私有空间；应用偏好、授权选择与已选应用范围保存在本机。应用已关闭系统备份。加密不能防止设备被完全控制后发生泄露。\n\n生产版不保存截图、识别文字、草稿或候选为历史。处理中的图片和候选会临时存在内存，关闭会话、暂停或进程结束后不再保留为应用数据。错误日志仅记录类别与耗时等诊断字段。你主动复制的内容会进入系统剪贴板，分享或发送的内容由接收方保存。")
        section("反馈、修改与删除", "反馈描述只在当前反馈页面暂存，不自动上传。设备与状态摘要默认不附加；勾选后仅包含版本、厂商型号、Android API、配置是否存在、权限及功能开关、选中应用数量、网络和电池优化状态，不附截图、聊天、密钥、模型 ID、个人资料或设备唯一标识。预览中的全部内容将用于复制或分享。\n\n可在个人资料中停用或清空资料，在模型设置中删除密钥，在应用管理中调整读取范围；撤回读取同意会暂停助手、关闭本机识别并恢复逐次选区确认。系统无障碍开关由你在系统设置中关闭。清除应用存储或卸载可删除本机设置。已经提交的模型请求、系统剪贴板及已发邮件需按对应服务规则处理。")
        body.add(Ui.nav(this, "管理个人资料", "停用、编辑或清空", "person") { startActivity(Intent(this, PersonalProfileActivity::class.java)) }, 14)
        body.add(Ui.nav(this, "管理模型凭证", "修改或删除本机密钥", "spark") { startActivity(Intent(this, SettingsActivity::class.java)) }, 10)
        body.add(Ui.button(this, "撤回读取同意并暂停", false) {
            AlertDialog.Builder(this).setTitle("撤回读取同意？")
                .setMessage("将暂停助手，关闭微信本机识别，恢复逐次选区确认。密钥、个人资料及已选应用保留；下次启用需重新阅读并同意。系统无障碍开关需你手动关闭。")
                .setNegativeButton("取消", null).setPositiveButton("撤回并暂停") { _, _ ->
                    AppSettings(this).withdrawReadingConsent(); ReplyAccessibilityService.refresh(); render()
                }.show()
        }, 18)
        body.add(Ui.button(this, "联系开发者", false) { startActivity(Intent(this, FeedbackActivity::class.java)) }, 10)
    }
}

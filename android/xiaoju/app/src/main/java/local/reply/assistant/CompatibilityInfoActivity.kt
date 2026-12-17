package local.reply.assistant

import android.app.Activity
import android.os.Bundle
import local.reply.assistant.Ui.add

class CompatibilityInfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = Ui.screen(this, "兼容性与使用边界", "验证记录截至 ${ReleaseInfo.PRIVACY_DATE}，后续版本变化需重新核对。")
        fun card(title: String, text: String) {
            val card = Ui.card(this); card.add(Ui.text(this, title, 17f, bold = true)); card.add(Ui.text(this, text, 14f, Ui.muted), 12); body.add(card, 14)
        }
        card("已验证的设备与路径", "小米 14 · Android 16 / API 36\nQQ 9.3.0、微信 8.0.77\n\n已验证文字私聊 / 群聊、键盘展开与收起、候选布局、本机识别和草稿保护的本地样例路径。特定 QQ 群的空输入框已修复，用户确认可填入。个人资料的加密保存、停用排除与清空已通过真机本地样例验证。\n\n这些记录不能代表所有版本、机型或真实模型输出均已通过。")
        card("安装与使用条件", "当前安装包：Android 14 及以上，ARM64 手机。统一服务免配模型，当前本地联调依赖电脑服务与 USB 联调连接；个人模型为可选的高级方式。QQ 主要使用控件识别；微信自动识别需单独同意本机画面识别。其他应用为手动入口，自动填入取决于输入框是否可可靠识别。")
        card("入口或填入不稳定时", "先查看“权限与环境自检”的系统开关和服务实际连接；小米等厂商还需检查后台自启动及省电策略。\n\n键盘收起时可能需要先唤起输入框并重新核对聊天，因此会有短暂等待。无法可靠填入时提供复制。语音输入、只读群聊、受保护页面和特殊编辑框可能不支持。\n\n切换聊天、页面更新、同名联系人可能使核对失败。请始终核对聊天对象、截图选区及最终内容。")
        card("仍待覆盖", "华为、荣耀、OPPO、vivo、三星等机型；Android 14 / 15 真机；大字体、横屏、分屏、悬浮键盘、深色界面；弱网、限流、长时间后台和耗电；多种聊天皮肤与不同客户端版本。\n\n真实模型的回复质量、敏感内容与异常结果需独立评测，单元测试和本地样例不能替代。")
    }
}

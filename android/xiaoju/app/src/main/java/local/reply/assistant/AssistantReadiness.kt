package local.reply.assistant

enum class AssistantReadiness(val title: String, val primary: String, val detail: String) {
    PAUSED("助手已暂停", "启用助手", "启用后，在已选择的聊天应用中使用。"),
    CONSENT("等待确认读取范围", "了解并启用", "请先了解页面读取和截图上传的范围。"),
    PERMISSION("无障碍权限待开启", "开启无障碍服务", "按系统提示开启小句服务，悬浮入口才会出现。"),
    DISCONNECTED("服务尚未连接", "检查服务连接", "系统开关已开启，但小句尚未连接。请检查服务和后台运行设置。"),
    MODEL("模型待配置", "配置模型", "连接你的图片理解模型后，即可生成接话建议。"),
    SERVICE("接话服务待连接", "账号与用量", "统一服务尚未开放连接，可先体验本地演示。"),
    APPS("尚未选择应用", "选择聊天应用", "选择要使用的应用，助手才会在其中显示入口。"),
    READY("助手已就绪", "打开聊天应用", "服务已连接，打开已选择应用的文字聊天即可使用。");

    companion object {
        fun evaluate(enabled: Boolean, consent: Boolean, permission: Boolean, connected: Boolean,
            configured: Boolean, hasApps: Boolean): AssistantReadiness = when {
            !enabled -> PAUSED
            !consent -> CONSENT
            !permission -> PERMISSION
            !connected -> DISCONNECTED
            !configured -> MODEL
            !hasApps -> APPS
            else -> READY
        }
    }
}

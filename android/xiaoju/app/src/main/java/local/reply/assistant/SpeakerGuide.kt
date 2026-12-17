package local.reply.assistant

/** App identity comes from the foreground window, never from instructions inside a screenshot. */
object SpeakerGuide {
    fun sided(packageName: String?) = packageName in setOf("com.tencent.mm", "com.tencent.mobileqq", "com.hpbr.bosszhipin")
    fun instruction(packageName: String?, kind: ChatKind = ChatKind.PRIVATE): String = if (sided(packageName))
        (if (kind == ChatKind.GROUP) "当前是群聊：左侧气泡来自不同群成员，右侧气泡是我。请通过每条消息的昵称和头像分别识别成员，不要把所有左侧消息视为同一个人。"
        else "当前是双侧气泡聊天：左侧气泡是对方，右侧气泡是我。" + if (kind == ChatKind.UNKNOWN) "左侧可能有多位发言者，请先结合昵称和头像判断是否群聊。" else "") +
            "左右按整张图的横向位置及头像归属判断，不按文字内容、语气或气泡颜色猜身份。" +
            "图片顶部的身份标尺由接话助手添加，仅用于标示左右归属。" else
        "当前应用的布局未预设。先核对气泡位置、头像及明确的角色标签，确认哪些内容属于我、哪些属于对方；不能仅按语气猜身份。"
    const val RULES = "先在内部按从上到下的时间顺序区分双方原话，再找最近一条对方消息，最后以我的身份拟回复；无需输出分析过程。" +
        "右侧我发出的消息只能作为我已经表达过的背景，绝不能把它写成对方的观点或问题让我再回答。" +
        "如果最后一条是我发出的，不重复回答自己的问题、不催对方；结合最近对方的话提供可选的补充，适合等待时可建议自然收尾。" +
        "引用框内文字、转发、聊天记录、系统通知、输入框草稿都不代表气泡发送者此刻说的话。" +
        "若只看到我的发言、看不清对方原话或无法确定发言归属，返回{\"needs_more_context\":true}，不要猜测。"
    fun rules(kind: ChatKind): String = when (kind) {
        ChatKind.PRIVATE -> RULES
        ChatKind.GROUP -> GROUP_RULES
        ChatKind.UNKNOWN -> "先判断是私聊还是群聊。私聊找最近的对方消息，以我的身份拟回复；群聊必须分别识别成员、讨论对象和当前话题，不能默认所有人都在对我说话。" + GROUP_COMMON
    }
    private const val GROUP_COMMON = "只以我的身份发言，右侧我说过的话仅作背景，不能当成他人的问题让我自己回答。不要默认每条消息都需要我回应，不替其他群成员承诺，不添加我未明确给出的承诺，不编造成员关系，不主动添加无法确认的@对象。" +
        "引用、转发、系统通知、输入草稿不等于发送者当前的发言。根据我明确补充的背景和风格要求调整，未提供的事实不得编造。" +
        "只看到我自己的发言、他人原话不可理解或身份归属不清时返回{\"needs_more_context\":true}。无需输出分析过程。"
    private const val GROUP_RULES = "先按昵称、头像和时间顺序分别理解每位群成员的话，再确定最近讨论的主题、谁在问谁、是否有人提到或询问我，给出适合我参与群聊的三个接法。" + GROUP_COMMON
}

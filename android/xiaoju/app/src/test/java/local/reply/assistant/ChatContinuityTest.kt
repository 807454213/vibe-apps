package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class ChatContinuityTest {
    @Test fun titleIgnoresSmallerFragmentsOutsideItsMainRow() {
        val title = HeaderTitle.Line("测试朋友", Box(160, 38, 380, 88))
        val extra = HeaderTitle.Line("星期三", Box(480, 130, 590, 152))
        assertEquals("测试朋友", HeaderTitle.select(listOf(title, extra)))
        assertEquals("测试朋友", HeaderTitle.select(listOf(title)))
        val fragments = listOf(HeaderTitle.Line("测试", Box(160, 38, 260, 88)), HeaderTitle.Line("朋友", Box(270, 40, 380, 88)), extra)
        assertEquals("测试朋友", HeaderTitle.select(fragments))
        assertNull(HeaderTitle.select(emptyList()))
    }
    @Test fun primaryTitleSelectionCannotHideGroupOrNonChatMarkers() {
        assertTrue(WechatVisualRules.classify(listOf("测试朋友", "小字片段"), emptyList(), true, "测试朋友").chat)
        assertEquals(ChatKind.GROUP, WechatVisualRules.classify(listOf("讨论组", "(32)"), emptyList(), true, "讨论组").kind)
        assertFalse(WechatVisualRules.classify(listOf("微信"), listOf("微信", "通讯录"), true, "误识别标题").chat)
    }
    @Test fun recognitionGapKeepsOnlySameWindowEntryForBoundedTime() {
        val presence = ChatPresence()
        assertTrue(presence.visible("wechat:1", true, false, 100))
        assertTrue(presence.visible("wechat:1", false, false, 700))
        assertFalse(presence.visible("wechat:1", false, false, 2500))
        assertTrue(presence.visible("wechat:1", true, false, 2600))
        assertFalse(presence.visible("wechat:1", false, true, 2700))
        assertFalse(presence.visible("wechat:2", false, false, 2800))
    }
    @Test fun upperPanelStaysAboveMidpointAndKeyboard() {
        for (keyboard in listOf(null, 1569, 1100)) {
            val area = CandidateLayout.area(2670, 134, keyboard, 3f)
            assertTrue(area.y >= 0)
            assertTrue(134 + area.y + area.maximum <= 1335)
            if (keyboard != null) assertTrue(134 + area.y + area.maximum < keyboard)
            assertTrue(area.maximum > 300)
        }
    }
    @Test fun ignoresSmallPixelNoiseButDetectsMessageSizedChanges() {
        val original = "v:" + "a".repeat(384)
        assertFalse(ContentSignature.differs(original, "v:b" + "a".repeat(383)))
        assertTrue(ContentSignature.differs(original, "v:" + "h".repeat(24) + "a".repeat(360)))
        assertTrue(ContentSignature.differs("t:one", "t:two"))
    }
    @Test fun contentNoticeNeedsTwoSamplesAndRebasesOnKeyboardReflow() {
        val watch = ConversationWatch()
        assertFalse(watch.observe("closed", "t:old"))
        assertFalse(watch.observe("closed", "t:new"))
        assertTrue(watch.observe("closed", "t:new"))
        assertFalse(watch.observe("keyboard", "t:reflow"))
        assertFalse(watch.observe("keyboard", "t:latest"))
        assertTrue(watch.observe("keyboard", "t:latest"))
        watch.reset()
        assertFalse(watch.observe("keyboard", "t:latest"))
    }
    @Test fun repeatedRefreshOfOneImageCannotCountAsTwoNewFrames() {
        val watch = ConversationWatch()
        assertFalse(watch.observe("same", "t:old", 1))
        assertFalse(watch.observe("same", "t:new", 2))
        assertFalse(watch.observe("same", "t:new", 2))
        assertTrue(watch.observe("same", "t:new", 3))
    }
    @Test fun visualSummaryIsCompactAndDependsOnBodyPixels() {
        val first = ContentSignature.visual(160, 240) { _, _ -> 240 }
        val next = ContentSignature.visual(160, 240) { _, y -> if (y > 150) 80 else 240 }
        assertEquals(386, first.length)
        assertTrue(ContentSignature.differs(first, next))
        assertFalse(ContentSignature.differs(first, ContentSignature.visual(160, 240) { _, _ -> 241 }))
    }
}

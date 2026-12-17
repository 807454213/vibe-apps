package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class ConversationFeaturesTest {
    @Test fun recognizesGroupCountsAndKeepsBaseTitle() {
        for (title in listOf("同学群(20)", "同学群（21人）", "同学群（ 22 ）")) {
            assertTrue(GroupTitle.isGroup(title))
            assertEquals("同学群", GroupTitle.identity(title, ChatKind.GROUP))
        }
        assertEquals("朋友(20)", GroupTitle.identity("朋友(20)", ChatKind.PRIVATE))
        assertFalse(GroupTitle.isGroup("王同学"))
    }
    @Test fun refinementPreservesMeaningfulTextAndAllowsClearing() {
        assertEquals("对方是新同事\n轻松一点🙂", Refinement.validate("  对方是新同事\r\n轻松一点🙂  "))
        assertEquals("", Refinement.validate("  "))
        assertEquals(1000, Refinement.validate("字".repeat(1000)).length)
    }
    @Test fun refinementRejectsOversizeAndControlCharacters() {
        for (bad in listOf("字".repeat(1001), "背景\u0000内容")) {
            try { Refinement.validate(bad); fail("Expected invalid instruction") }
            catch (failure: ReplyFailure) { assertEquals(FailureKind.INSTRUCTION, failure.kind) }
        }
    }
    @Test fun dismissOnlyAcceptsTheVisibleTargetBounds() {
        val area = Box(400, 2100, 800, 2300)
        assertTrue(BubbleDismiss.contains(area, 600f, 2200f))
        assertTrue(BubbleDismiss.contains(area, 400f, 2100f))
        assertFalse(BubbleDismiss.contains(area, 399f, 2200f))
        assertFalse(BubbleDismiss.contains(area, 600f, 2301f))
        assertFalse(BubbleDismiss.contains(Box(0, 0, 0, 0), 0f, 0f))
    }
    @Test fun sameNameAndMessagesDoNotMergePrivateAndGroupIdentity() {
        assertNotEquals(ChatIdentity("测试", "same", ChatKind.PRIVATE), ChatIdentity("测试", "same", ChatKind.GROUP))
    }
}

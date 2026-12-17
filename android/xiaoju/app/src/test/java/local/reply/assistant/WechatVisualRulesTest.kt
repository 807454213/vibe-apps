package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class WechatVisualRulesTest {
    @Test fun composerRequiresTitleAndRejectsHomeAndSearch() {
        assertTrue(WechatVisualRules.classify(listOf("小林"), emptyList(), true).chat)
        assertFalse(WechatVisualRules.classify(emptyList(), emptyList(), true).chat)
        assertFalse(WechatVisualRules.classify(listOf("微信"), listOf("微信", "通讯录", "发现", "我"), true).chat)
        assertFalse(WechatVisualRules.classify(listOf("搜索"), emptyList(), true).chat)
        assertFalse(WechatVisualRules.classify(listOf("小林"), emptyList(), false).chat)
    }
    @Test fun groupAndChangedContact() {
        val group = WechatVisualRules.classify(listOf("同学(12)"), emptyList(), true)
        assertTrue(group.chat); assertEquals(ChatKind.GROUP, group.kind)
        assertEquals(group.contactKey, WechatVisualRules.classify(listOf("同学（13）"), emptyList(), true).contactKey)
        val a = WechatVisualRules.classify(listOf("小林"), emptyList(), true)
        assertNotEquals(a.contactKey, WechatVisualRules.classify(listOf("小王"), emptyList(), true).contactKey)
        assertEquals(a.contactKey, WechatVisualRules.classify(listOf("小林", "正在输入…"), emptyList(), true).contactKey)
        assertFalse(a.contactKey!!.contains("小林"))
    }
    @Test fun voiceComposerAndTraditionalHome() {
        assertTrue(WechatVisualRules.classify(listOf("文件传输助手"), listOf("按住 说话"), false).chat)
        assertFalse(WechatVisualRules.classify(listOf("小林"), listOf("通訊錄", "發現"), true).chat)
    }
    @Test fun inputShapeInLightAndDarkThemes() {
        for ((background, field) in listOf(0xffeeeeee.toInt() to 0xffffffff.toInt(), 0xff202020.toInt() to 0xff303030.toInt())) {
            val pixels = IntArray(300 * 95) { background }
            for (y in 38..78) for (x in 42..240) pixels[y * 300 + x] = field
            val band = WechatVisualRules.composerBand(pixels, 300, 95, 1f)
            assertNotNull(band); assertEquals(38, band!!.first); assertEquals(78, band.last)
        }
    }
    @Test fun plainFooterAndThinDividerAreNotInput() {
        val pixels = IntArray(300 * 95) { 0xffeeeeee.toInt() }
        assertNull(WechatVisualRules.composerBand(pixels, 300, 95, 1f))
        for (x in 42..240) pixels[40 * 300 + x] = -1
        assertNull(WechatVisualRules.composerBand(pixels, 300, 95, 1f))
    }
}

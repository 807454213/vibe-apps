package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class WeChatPageClassifierTest {
    private val window = Box(0, 60, 1200, 2600)
    private fun nodes(title: String = "小林", inputY: Int = 2200) = listOf(
        UiElement(0, -1, window, widget = "FrameLayout"),
        UiElement(1, 0, Box(140, 100, 800, 180), text = title, widget = "TextView"),
        UiElement(2, 0, Box(0, 220, 1200, inputY - 15), widget = "ListView", scrollable = true),
        UiElement(3, 2, Box(130, 300, 730, 400), text = "周末想出去走走"),
        UiElement(4, 2, Box(400, 500, 1100, 600), text = "想去哪种地方呀"),
        UiElement(5, 0, Box(130, inputY, 900, inputY + 120), text = "", editable = true, widget = "EditText")
    )
    private fun page(nodes: List<UiElement> = nodes(), pkg: String = "com.tencent.mm") =
        WeChatPageClassifier.analyze(nodes, window, 9, pkg, 3f)
    @Test fun detectsPrivateChatAndExcludesHeaderAndDraft() {
        val result = page()!!
        assertEquals("小林", result.identity.title)
        assertTrue(result.crop.top > 180)
        assertTrue(result.crop.bottom < result.input.bounds.top)
        assertEquals(9, result.windowId)
    }
    @Test fun worksWithKeyboardAndLongDraft() {
        val nodes = nodes(inputY = 1400).map { if (it.editable) it.copy(text = "我的原有草稿，不要覆盖") else it }
        assertEquals("我的原有草稿，不要覆盖", page(nodes)!!.draft)
        assertTrue(page(nodes)!!.crop.bottom < 1400)
    }
    @Test fun acceptsGroupsButRejectsOtherAppsAndAmbiguousInputs() {
        assertEquals(ChatKind.GROUP, page(nodes("朋友群(12)"))!!.kind)
        assertEquals("朋友群", page(nodes("朋友群（12）"))!!.identity.title)
        assertNull(page(nodes("群资料")))
        assertNull(page(pkg = "com.example.bank"))
        assertNull(page(nodes() + UiElement(6, 0, Box(150, 1800, 1000, 1900), editable = true)))
    }
    @Test fun rejectsSearchPagesAndMissingConversationHeader() {
        assertNull(page(nodes().map { if (it.editable) it.copy(bounds = Box(100, 120, 900, 220)) else it }))
        assertNull(page(nodes().filter { it.index != 1 }))
    }
    @Test fun detectsChatAndMessageChangesButNotDraftChanges() {
        val original = page()!!.identity
        assertNotEquals(original, page(nodes("另一个朋友"))!!.identity)
        assertNotEquals(original, page(nodes().map { if (it.index == 3) it.copy(text = "新消息来了") else it })!!.identity)
        assertEquals(original, page(nodes().map { if (it.editable) it.copy(text = "新草稿") else it })!!.identity)
    }
    @Test fun ignoresTimestampOnlyChanges() {
        val original = nodes() + UiElement(7, 2, Box(500, 650, 650, 680), text = "12:30")
        assertEquals(page(original)!!.identity, page(original.map { if (it.index == 7) it.copy(text = "12:31") else it })!!.identity)
    }
    @Test fun keepsMessagesBeginningWithTodayAndRepeatedMessages() {
        val first = nodes().map { if (it.index == 3) it.copy(text = "今天有点累") else it }
        val second = first.map { if (it.index == 3) it.copy(text = "今天很开心") else it }
        assertNotEquals(page(first)!!.identity, page(second)!!.identity)
        val repeated = first + UiElement(8, 2, Box(130, 700, 730, 800), text = "今天有点累")
        assertNotEquals(page(first)!!.identity, page(repeated)!!.identity)
    }
}

package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class ChatDetectionTest {
    private val bounds = Box(0, 0, 1200, 2670)
    private fun qq(title: String = "测试联系人", inputTop: Int = 2394) = listOf(
        UiElement(0, -1, bounds, widget = "FrameLayout"),
        UiElement(1, 0, Box(114, 157, 588, 226), text = title, widget = "TextView"),
        UiElement(2, 0, Box(114, 232, 249, 271), text = "在线", widget = "TextView"),
        UiElement(3, 0, Box(1080, 173, 1152, 245), description = "聊天设置", widget = "ImageView"),
        UiElement(4, 0, Box(0, 284, 1200, inputTop - 19), widget = "RecyclerView", scrollable = true),
        UiElement(5, 0, Box(48, inputTop, 900, inputTop + 126), widget = "EditText", editable = true, viewId = "com.tencent.mobileqq:id/input")
    )
    private fun detect(nodes: List<UiElement>) = ChatDetection.fromNodes(ChatApp.QQ, nodes, bounds, 3, 3f)
    @Test fun qqPrivateChatUsesActualMessageBounds() {
        val scene = detect(qq())!!
        assertEquals("nodes", scene.method)
        assertEquals(ChatKind.UNKNOWN, scene.kind)
        assertEquals(Box(0, 284, 1200, 2375), scene.crop)
        assertNotNull(scene.contactKey)
        assertFalse(scene.contactKey!!.contains("测试联系人"))
    }
    @Test fun qqKeyboardDoesNotEnterSelection() {
        val scene = detect(qq(inputTop = 1450))!!
        assertTrue(scene.crop!!.bottom < 1450)
    }
    @Test fun groupMarkersAndCountsAreAcceptedWithoutLosingIdentityOnCountChanges() {
        val group = detect(qq("测试群(12)"))!!
        assertEquals(ChatKind.GROUP, group.kind)
        assertEquals(group.contactKey, detect(qq("测试群(30)"))!!.contactKey)
        assertEquals(ChatKind.GROUP, detect(qq().map { if (it.index == 3) it.copy(description = "群聊设置") else it })!!.kind)
    }
    @Test fun homepageAndSearchAreNotChat() {
        assertNull(detect(qq().filterNot { it.editable }))
        assertNull(detect(qq().map { if (it.editable) it.copy(bounds = Box(100, 150, 1000, 250)) else it }))
    }
    @Test fun contactChangesInvalidateSceneKeyWhileDraftDoesNot() {
        val original = detect(qq())!!
        assertNotEquals(original.contactKey, detect(qq("另一个测试联系人"))!!.contactKey)
        assertEquals(original.contactKey, detect(qq().map { if (it.editable) it.copy(text = "临时草稿") else it })!!.contactKey)
    }
    @Test fun supportedPackagesAreExact() {
        assertEquals(ChatApp.QQ, ChatApp.fromPackage("com.tencent.mobileqq"))
        assertNull(ChatApp.fromPackage("com.tencent.mobileqq.fake"))
        assertNull(ChatApp.fromPackage("com.example.bank"))
    }
    @Test fun measuredCropScalesFromWindowCoordinates() {
        assertEquals(Box(0, 50, 600, 800), CompatibilityCrop.fromWindow(600, 1000,
            Box(100, 200, 1300, 2200), Box(100, 300, 1300, 1800)))
    }
    @Test fun selectedGenericChatLayoutCanProvideACrop() {
        val generic = ChatApp("com.example.chat", "Test Chat")
        val scene = ChatDetection.fromNodes(generic, qq(), bounds, 5, 3f)
        assertNotNull(scene)
        assertEquals("nodes", scene!!.method)
        assertNull(ChatDetection.fromNodes(generic, qq().filterNot { it.editable }, bounds, 5, 3f))
    }
}

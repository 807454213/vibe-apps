package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class ComposerFocusTest {
    private val window = Box(0, 0, 1200, 2670)
    private val scene = DetectedChat(Box(0, 320, 1200, 2502), "sample-contact", "local_vision", Box(240, 2526, 816, 2646))
    private fun point(app: ChatApp = ChatApp.WECHAT, value: DetectedChat? = scene, keyboard: Int? = null) =
        ComposerFocus.point(app, value, window, keyboard, 3f)
    @Test fun measuredTextComposerCanBeActivatedWithoutKeyboard() {
        val tap = point()!!
        assertEquals(528f, tap.x, .01f)
        assertEquals(2586f, tap.y, .01f)
    }
    @Test fun unknownVoiceOrOtherApplicationNeverGetsACoordinateTap() {
        assertNull(point(value = null))
        assertNull(point(value = scene.copy(composer = null)))
        assertNull(point(value = scene.copy(contactKey = null)))
        assertNull(point(value = scene.copy(method = "nodes")))
        assertNull(point(ChatApp.QQ))
        assertNull(point(ChatApp("other.app", "Other")))
    }
    @Test fun toolbarChatBodySendAreaOrOutOfBoundsCannotBeTapped() {
        listOf(Box(240, 150, 816, 270), Box(240, 1400, 816, 1520),
            Box(960, 2526, 1190, 2646), Box(-1, 2526, 816, 2646),
            Box(240, 2526, 816, 2700), Box(240, 2526, 816, 2540)).forEach {
            assertNull(point(value = scene.copy(composer = it)))
        }
        assertNull(point(value = scene.copy(crop = Box(0, 320, 1200, 2550))))
        assertNull(point(value = scene.copy(crop = null)))
    }
    @Test fun visibleKeyboardUsesExistingEditorPathAndWindowOffsetsRemainAbsolute() {
        assertNull(point(keyboard = 1569))
        val offset = ComposerFocus.point(ChatApp.WECHAT,
            scene.copy(crop = Box(100, 520, 1300, 2702), composer = Box(340, 2726, 916, 2846)),
            Box(100, 200, 1300, 2870), null, 3f)!!
        assertEquals(628f, offset.x, .01f)
        assertEquals(2786f, offset.y, .01f)
    }
}

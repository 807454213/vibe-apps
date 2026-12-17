package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class CropReviewPolicyTest {
    private val window = Box(0, 0, 1200, 2670)
    private val wechat = DetectedChat(Box(0, 310, 1200, 1350), "test-contact", "local_vision")
    private fun skip(app: ChatApp = ChatApp.WECHAT, scene: DetectedChat? = wechat,
                     requested: Boolean = true, automatic: Boolean = true, keyboard: Int? = 1560) =
        CropReviewPolicy.canSkip(requested, automatic, app, scene, window, keyboard)

    @Test fun defaultAndManualModesAlwaysRequireConfirmation() {
        assertFalse(skip(requested = false))
        assertFalse(skip(automatic = false))
        assertFalse(skip(ChatApp.QQ, wechat.copy(method = "nodes"), automatic = false))
    }
    @Test fun recognizedWechatAndQqCanSkipWithAndWithoutKeyboard() {
        assertTrue(skip())
        assertTrue(skip(keyboard = null))
        assertTrue(skip(ChatApp.QQ, wechat.copy(method = "nodes")))
        assertTrue(skip(ChatApp.QQ, wechat.copy(method = "nodes"), keyboard = null))
    }
    @Test fun otherApplicationsAlwaysKeepReviewEvenWithMeasuredCrop() {
        assertFalse(skip(ChatApp("com.hpbr.bosszhipin", "BOSS"), wechat.copy(method = "nodes")))
    }
    @Test fun missingIdentityCropOrExpectedRecognitionMethodCannotSkip() {
        assertFalse(skip(scene = null))
        assertFalse(skip(scene = wechat.copy(crop = null)))
        assertFalse(skip(scene = wechat.copy(contactKey = "")))
        assertFalse(skip(scene = wechat.copy(method = "nodes")))
        assertFalse(skip(ChatApp.QQ, wechat))
    }
    @Test fun invalidOrUnboundedCropsFallBackToConfirmation() {
        listOf(window, Box(0, 0, 1200, 1350), Box(0, 310, 1200, 2670),
            Box(-1, 310, 1200, 1350), Box(0, 310, 1201, 1350),
            Box(0, 310, 99, 1350), Box(0, 310, 1200, 409), Box(0, 500, 1200, 400)).forEach {
            assertFalse("Invalid selection must not bypass review: $it", skip(scene = wechat.copy(crop = it)))
        }
    }
    @Test fun keyboardOverlapAndUnknownKeyboardGeometryCannotSkip() {
        assertFalse(skip(keyboard = 1350))
        assertFalse(skip(keyboard = 1200))
        assertFalse(skip(keyboard = 0))
        assertFalse(skip(keyboard = 2800))
    }
}

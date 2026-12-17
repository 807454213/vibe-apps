package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class CompatibilityCropTest {
    private val window = Box(0, 0, 1200, 2670)
    @Test fun initialSelectionLeavesToolbarAndDraftOutside() {
        val area = CompatibilityCrop.initial(1200, 2670, window, 3f, null)
        assertTrue(area.top >= 300)
        assertTrue(area.bottom <= 2400)
        assertEquals(1200, area.width)
    }
    @Test fun keyboardAndInputAreaStayBelowInitialSelection() {
        val area = CompatibilityCrop.initial(1200, 2670, window, 3f, 1560)
        assertTrue(area.bottom <= 1560 - 264)
        assertTrue(area.height >= 100)
    }
    @Test fun screenshotScaleAndWindowOffsetAreRespected() {
        val area = CompatibilityCrop.initial(600, 1000, Box(100, 200, 1300, 2200), 3f, 1600)
        assertEquals(168, area.top)
        assertEquals(568, area.bottom)
    }
    @Test fun fullscreenKeyboardBoundsUseConservativeDefault() {
        val area = CompatibilityCrop.initial(1200, 2670, window, 3f, 0)
        assertEquals(1335, area.bottom)
    }
    @Test fun crossedOrExtremeSlidersCannotCreateEmptyOrOutOfBoundsCrop() {
        listOf(1f to 0f, -1f to 2f, .9f to .8f).forEach { (top, bottom) ->
            val area = CompatibilityCrop.selected(1200, 2670, top, bottom)
            assertTrue(window.contains(area)); assertTrue(area.height >= 100)
        }
    }
}

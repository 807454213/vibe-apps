package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class RecognitionTimingTest {
    @Test fun keyboardOrWindowTransitionUsesShortCaptureCooldown() {
        assertEquals(250L, RecognitionTiming.delay(1200, 1000, 0, true))
        assertEquals(0L, RecognitionTiming.delay(1500, 1000, 0, true))
    }
    @Test fun steadyRecognitionRetainsItsNormalInterval() {
        assertEquals(1700L, RecognitionTiming.delay(1200, 1000, 0, false))
        assertEquals(0L, RecognitionTiming.delay(3000, 1000, 0, false))
    }
    @Test fun manualScreenshotDeferralWinsOverAnUrgentRefresh() {
        assertEquals(900L, RecognitionTiming.delay(1200, 1000, 2100, true))
        assertEquals(900L, RecognitionTiming.delay(2000, 1000, 2100, false))
    }
    @Test fun repeatedContentEventsCannotPostponeAnEarlierRefresh() {
        val first = RecognitionTiming.refreshAt(1000, 0, 50)
        assertEquals(1050L, first)
        assertEquals(first, RecognitionTiming.refreshAt(1020, first, 220))
        assertEquals(1030L, RecognitionTiming.refreshAt(1000, 1220, 30))
    }
}

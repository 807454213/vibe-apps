package cn.bandlink.guard;

import org.junit.Test;
import static org.junit.Assert.*;

public class SignalWindowTest {
    private final SignalWindow window = new SignalWindow();
    private long now = 10_000;
    private long lastAlert = -1;

    private boolean sample(int rssi) {
        now += 1_000;
        assertTrue(window.add(now, rssi));
        boolean alert = window.shouldAlert(now, -82, 6, 4_000, 30_000, lastAlert);
        if (alert) lastAlert = now;
        return alert;
    }

    private int feed(int count, int rssi) {
        int alerts = 0;
        for (int i=0; i<count; i++) if (sample(rssi)) alerts++;
        return alerts;
    }

    @Test public void requiresStrongBaselineMedianAndSustainedWeakness() {
        assertEquals(0, feed(10, -90));
        assertEquals(0, feed(5, -70));
        assertEquals(0, feed(2, -95)); // two obstructed samples
        assertEquals(0, feed(5, -70));
        assertEquals(0, feed(6, -90)); // weak median for only three full seconds
        assertTrue(sample(-90));
        assertEquals(0, feed(40, -90));
    }

    @Test public void needsRecoveryAndRespectsCooldown() {
        feed(5, -70);
        assertEquals(1, feed(8, -90));
        assertEquals(0, feed(8, -79)); // above low threshold, below rearm threshold
        assertEquals(0, feed(8, -90));
        feed(5, -73);
        assertEquals(0, feed(7, -90));
        assertEquals(1, feed(12, -90));
    }

    @Test public void missingBroadcastsCannotTriggerOrExtendWeakInterval() {
        feed(5, -68);
        feed(4, -94);
        now += 22_000;
        assertEquals(0, feed(15, -94));
        assertEquals(0, feed(5, -70));
        assertEquals(1, feed(8, -91));
    }

    @Test public void duplicateAndUnavailableReadingsCannotFillWindow() {
        assertTrue(window.add(now, -70));
        assertFalse(window.add(now, -100));
        assertFalse(window.add(now+500, -100));
        assertFalse(window.add(now+900, 127));
        assertNull(window.median());
    }
}

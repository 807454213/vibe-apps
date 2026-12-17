package cn.bandlink.guard;

import java.util.ArrayDeque;
import java.util.Arrays;

/** All times belong to the phone's elapsed-realtime clock, including scan timestamps. */
final class SignalWindow {
    static final long MAX_GAP = 6_000;
    private static final long MAX_AGE = 9_000;
    private static final int SIZE = 5;
    record Reading(long time, int rssi) {}
    private final ArrayDeque<Reading> window = new ArrayDeque<>();
    private long weakSince = -1;
    boolean armed;

    void reset() {
        window.clear();
        armed = false;
        weakSince = -1;
    }

    boolean add(long time, int rssi) {
        Reading last = window.peekLast();
        if (rssi < -127 || rssi > 126 || (last != null && time - last.time < 650)) {
            return false;
        }
        if (last != null && time - last.time > MAX_GAP) reset();
        while (!window.isEmpty() && (window.size() >= SIZE || time - window.peekFirst().time > MAX_AGE)) {
            window.removeFirst();
        }
        window.addLast(new Reading(time, rssi));
        return true;
    }

    Integer median() {
        if (window.size() < 3) return null;
        int[] values = new int[window.size()];
        int i = 0;
        for (Reading reading : window) values[i++] = reading.rssi;
        Arrays.sort(values);
        return Math.round((values[(i-1)/2] + values[i/2]) / 2f);
    }

    boolean shouldAlert(long time, int threshold, int hysteresis, long holdMs,
                        long cooldownMs, long lastAlert) {
        Integer strength = median();
        if (strength == null) return false;
        if (strength >= threshold + hysteresis) armed = true;
        if (!armed || strength >= threshold) {
            weakSince = -1;
            return false;
        }
        if (weakSince < 0) weakSince = time;
        if (time - weakSince < holdMs) return false;
        if (lastAlert >= 0 && time >= lastAlert && time - lastAlert < cooldownMs) return false;
        armed = false;
        weakSince = -1;
        return true;
    }
}

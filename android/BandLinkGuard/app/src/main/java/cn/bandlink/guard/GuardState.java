package cn.bandlink.guard;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Locale;

/** Activity, RSSI callbacks and service events are serialized on the main looper. */
final class GuardState {
    static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static GuardState instance;
    final SharedPreferences prefs;
    final SignalWindow window = new SignalWindow();
    private final ArrayDeque<SignalWindow.Reading> history = new ArrayDeque<>();
    private final ArrayDeque<String> events = new ArrayDeque<>();
    boolean service, sampling;
    Boolean classicConnected;
    long started, lastSample = -1, maxGap, samples, phoneScreenOffSamples;
    int lastRssi;
    String sampleProblem = "";
    String relayStatus = "未启动";

    static GuardState get(Context context) {
        if (instance == null) instance = new GuardState(context.getApplicationContext());
        return instance;
    }

    private GuardState(Context context) {
        prefs = context.getSharedPreferences("monitor", Context.MODE_PRIVATE);
        try {
            JSONArray saved = new JSONArray(prefs.getString("events", "[]"));
            for (int i=0; i<saved.length() && i<45; i++) events.addLast(saved.getString(i));
        } catch (JSONException ignored) {}
    }

    int threshold() { return prefs.getInt("relativeThreshold", -18); }
    int hysteresis() { return prefs.getInt("relativeHysteresis", 9); }
    int hold() { return prefs.getInt("relativeHold", 2); }
    int cooldown() { return prefs.getInt("cooldown", 75); }
    boolean warnings() { return prefs.getBoolean("relativeWarnings", true); }
    boolean alarm() { return prefs.getBoolean("alarm", false); }

    void log(String message) {
        events.addFirst(LocalTime.now().format(CLOCK) + "  " + message);
        while (events.size() > 45) events.removeLast();
        prefs.edit().putString("events", new JSONArray(events).toString()).apply();
    }

    String logText() { return String.join("\n\n", events); }

    void beginSampling() {
        window.reset();
        history.clear();
        lastSample = -1;
        samples = phoneScreenOffSamples = maxGap = 0;
        sampleProblem = "";
        sampling = true;
        started = SystemClock.elapsedRealtime();
    }

    void record(long time, int rssi, boolean screenOff) {
        if (lastSample >= 0) maxGap = Math.max(maxGap, time - lastSample);
        lastSample = time;
        lastRssi = rssi;
        samples++;
        if (screenOff) phoneScreenOffSamples++;
        if (history.size() >= 5) history.removeFirst();
        history.addLast(new SignalWindow.Reading(time, rssi));
        if (samples == 1) log("收到目标手环首个相对信号读数，" + rssi + " dB");
    }

    String recent(long now) {
        if (history.isEmpty()) return "无目标样本";
        StringBuilder text = new StringBuilder();
        for (SignalWindow.Reading r : history) {
            if (text.length() > 0) text.append("，");
            text.append(r.rssi()).append(" (").append(Math.max(0, now-r.time())/1000).append(" 秒前)");
        }
        return text.toString();
    }

    boolean fresh(long now) { return sampling && lastSample >= 0 && now-lastSample <= SignalWindow.MAX_GAP; }
    String status(long now) {
        if (!sampling) return sampleProblem.isEmpty() ? (service ? "静默服务运行中" : "监测已停止") : sampleProblem;
        if (samples == 0) return now-started >= 60_000
                ? "未读到目标信号，弱信号预警不可用" : "等待目标手环信号";
        if (!fresh(now)) return "样本已过期，等待新读数";
        if (Boolean.FALSE.equals(classicConnected)) return "系统已报告经典蓝牙断开";
        if (!warnings()) return "采集中 · 弱信号预警关闭";
        return window.armed ? "预警已布防" : "等待信号恢复到布防阈值";
    }
}

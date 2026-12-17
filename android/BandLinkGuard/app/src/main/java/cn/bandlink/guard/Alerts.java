package cn.bandlink.guard;

import org.json.JSONObject;
import org.json.JSONException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class Alerts {
    static final int MONITOR_ID = 1;
    static final String MONITOR = "monitor_silent";
    static final String PC = "windows_notices";
    static final String WARNING = "weak_signal";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT);

    static void channels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel quiet = new NotificationChannel(MONITOR, "后台监测 · 静默", NotificationManager.IMPORTANCE_LOW);
        quiet.setSound(null, null);
        quiet.enableVibration(false);
        quiet.setShowBadge(false);
        manager.createNotificationChannel(quiet);
        NotificationChannel alert = new NotificationChannel(WARNING, "预警与测试", NotificationManager.IMPORTANCE_HIGH);
        alert.enableVibration(true);
        manager.createNotificationChannel(alert);
        NotificationChannel pc = new NotificationChannel(PC, "电脑通知", NotificationManager.IMPORTANCE_HIGH);
        pc.enableVibration(true);
        manager.createNotificationChannel(pc);
    }

    static Notification.Builder builder(Context context, String channel) {
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_guard).setContentIntent(tap);
    }

    static Notification monitor(Context context) {
        // The service never reposts this notification when RSSI changes.
        return builder(context, MONITOR)
                .setContentTitle("腕讯正在运行").setContentText("点按查看无线连接与手环信号")
                .setLocalOnly(true).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .setSound(null).setVibrate(null).setPriority(Notification.PRIORITY_LOW)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setCategory(Notification.CATEGORY_SERVICE).build();
    }

    static boolean send(Context context, boolean test, Integer median) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        GuardState state = GuardState.get(context);
        NotificationChannel channel = manager.getNotificationChannel(WARNING);
        if (!manager.areNotificationsEnabled() || channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            state.log("预警通知未发送，请打开通知权限及「预警与测试」渠道");
            return false;
        }
        int seq = state.prefs.getInt("sequence", 0) % 1_000_000 + 1;
        state.prefs.edit().putInt("sequence", seq).apply();
        String stamp = LocalTime.now().format(CLOCK) + " · #" + seq;
        String title = test ? "手环熄屏震动测试" : "手机即将断连，请检查手机";
        String body = (test ? "这是一条手环测试提醒" : "手环信号已降至 " + median + " dB") + "  " + stamp;
        Notification notification = builder(context, WARNING)
                .setContentTitle(title).setContentText(body)
                .setLocalOnly(false).setOngoing(false).setAutoCancel(true).setShowWhen(true)
                .setTimeoutAfter(120_000).setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_REMINDER).build();
        try {
            manager.notify(10_000 + seq, notification);
            state.log((test ? "测试通知" : "弱信号预警 " + median + " dB") + "已提交给手机系统 · #" + seq);
            return true;
        } catch (SecurityException ex) {
            state.log("通知被系统拒绝，请检查通知权限");
            return false;
        }
    }
    static boolean postPc(Context context, JSONObject notice) throws JSONException {
        String id = PcSources.id(notice);
        PcSources.remember(context, id, notice.optString("appName", id));
        String mode = PcSources.mode(context, id);
        if (PcSources.OFF.equals(mode)) return true;
        String title = notice.getString("title").trim();
        String body = PcSources.TITLE.equals(mode) ? "" : notice.getString("body").trim();
        String key = notice.getString("key");
        if (title.isEmpty() || title.length() > 160 || body.length() > 1000
                || !key.matches("[0-9a-f]{32}")) return false;
        channels(context);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(Alerts.PC).getImportance()
                == NotificationManager.IMPORTANCE_NONE) return false;
        Notification.Builder pc = builder(context, Alerts.PC)
                .setContentTitle("电脑 · " + title)
                .setSubText(PcSources.label(id, notice.optString("appName")))
                .setLocalOnly(false).setOngoing(false).setOnlyAlertOnce(true)
                .setAutoCancel(true).setShowWhen(true).setTimeoutAfter(120_000)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_EVENT);
        if (!body.isEmpty()) pc.setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body));
        manager.notify("pc-" + key, 2, pc.build());
        return true;
    }
}

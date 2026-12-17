package app.qingping.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;

final class ProtectionSettings {
    static final int DEFAULT = 0;
    static final int EARLY_RETURN = 1;
    static final int EXCLUDED = 2;

    private final SharedPreferences preferences;

    ProtectionSettings(Context context) {
        preferences = context.getSharedPreferences("protection", Context.MODE_PRIVATE);
    }

    boolean enabled() {
        return preferences.getBoolean("enabled", true);
    }

    void setEnabled(boolean enabled) {
        preferences.edit().putBoolean("enabled", enabled).apply();
    }

    boolean jumpEnabled() {
        return preferences.getBoolean("jump_enabled", true);
    }

    void setJumpEnabled(boolean enabled) {
        preferences.edit().putBoolean("jump_enabled", enabled).apply();
    }

    int appRule(String packageName) {
        return preferences.getInt("rule." + packageName, DEFAULT);
    }

    boolean imageEnabled(String packageName) {
        return android.os.Build.VERSION.SDK_INT >= 34 && preferences.getBoolean("image." + packageName, false)
                && appRule(packageName) != EXCLUDED;
    }

    void setImageEnabled(String packageName, boolean enabled) {
        if (enabled) preferences.edit().putBoolean("image." + packageName, true).apply();
        else preferences.edit().remove("image." + packageName).apply();
    }

    void setAppRule(String packageName, int rule) {
        String key = "rule." + packageName;
        SharedPreferences.Editor editor = preferences.edit();
        if (rule == DEFAULT) {
            editor.remove(key);
        } else {
            editor.putInt(key, rule);
        }
        editor.apply();
    }

    void noteBoot(Context context) {
        recordBootEvent(context, "boot_count", "boot_notice");
    }

    void noteServiceConnection(Context context) {
        recordBootEvent(context, "connection_boot_count", "connection_time");
    }

    boolean connectedThisBoot(Context context) {
        return recordedThisBoot(context, "connection_boot_count", "connection_time");
    }

    boolean receivedBootThisSession(Context context) {
        return recordedThisBoot(context, "boot_count", "boot_notice");
    }

    private void recordBootEvent(Context context, String countKey, String timeKey) {
        preferences.edit()
                .putInt(countKey, currentBoot(context))
                .putLong(timeKey, System.currentTimeMillis())
                .apply();
    }

    private boolean recordedThisBoot(Context context, String countKey, String timeKey) {
        int boot = currentBoot(context);
        if (boot >= 0) {
            return boot == preferences.getInt(countKey, -1);
        }
        long now = System.currentTimeMillis();
        long recorded = preferences.getLong(timeKey, 0);
        return recorded > 0 && recorded <= now && recorded >= now - SystemClock.elapsedRealtime();
    }

    private static int currentBoot(Context context) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (SecurityException ignored) {
            return -1;
        }
    }
}

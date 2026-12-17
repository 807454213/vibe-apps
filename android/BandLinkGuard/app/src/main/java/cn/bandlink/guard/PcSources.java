package cn.bandlink.guard;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.Iterator;

final class PcSources {
    static final String FULL = "full", TITLE = "title", OFF = "off";
    static final String[] VALUES = {FULL, TITLE, OFF};
    static final String[] LABELS = {"完整内容", "仅标题", "关闭"};

    static SharedPreferences names(Context c) { return c.getSharedPreferences("pc_source_names", Context.MODE_PRIVATE); }
    static SharedPreferences rules(Context c) { return c.getSharedPreferences("pc_source_rules", Context.MODE_PRIVATE); }

    static String id(JSONObject notice) {
        String id = notice.optString("appId").trim();
        return id.isEmpty() ? "unknown" : id;
    }

    static String label(String id, String name) {
        if ("unknown".equals(id)) return "未识别来源";
        return name == null || name.trim().isEmpty() ? id : name.trim();
    }

    static void remember(Context c, String id, String name) {
        String display = label(id, name);
        if (!display.equals(names(c).getString(id, null))) names(c).edit().putString(id, display).apply();
    }

    static void mergeCatalog(Context c, JSONObject catalog) {
        SharedPreferences prefs = names(c);
        SharedPreferences.Editor edit = prefs.edit();
        for (Iterator<String> keys = catalog.keys(); keys.hasNext();) {
            String id = keys.next();
            String display = label(id, catalog.optString(id));
            if (!display.equals(prefs.getString(id, null))) edit.putString(id, display);
        }
        edit.apply();
    }

    static String mode(Context c, String id) { return rules(c).getString(id, FULL); }
    static void setMode(Context c, String id, int index) {
        rules(c).edit().putString(id, VALUES[index]).apply();
    }
    static int index(String mode) { return TITLE.equals(mode) ? 1 : OFF.equals(mode) ? 2 : 0; }
}

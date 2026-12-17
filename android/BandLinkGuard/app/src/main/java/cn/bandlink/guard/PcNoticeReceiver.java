package cn.bandlink.guard;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Receives a single Windows toast from the USB debugging shell. */
public final class PcNoticeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        setResultCode(Activity.RESULT_CANCELED);
        boolean policy = "cn.bandlink.guard.PC_POLICY".equals(intent.getAction());
        if (!policy && !"cn.bandlink.guard.PC_NOTICE".equals(intent.getAction())) return;
        String encoded = intent.getStringExtra("payload");
        if (encoded == null || encoded.length() > 12000) return;
        try {
            JSONObject notice = new JSONObject(new String(Base64.decode(encoded, Base64.DEFAULT), StandardCharsets.UTF_8));
            String id = PcSources.id(notice);
            if (policy) {
                PcSources.remember(context, id, notice.optString("appName", id));
                setResultData(PcSources.mode(context, id));
                setResultCode(Activity.RESULT_OK);
                return;
            }
            if (!Alerts.postPc(context, notice)) return;
            if (!PcSources.OFF.equals(PcSources.mode(context, id))) GuardState.get(context).log("电脑通知已提交给手机系统");
            setResultCode(Activity.RESULT_OK);
        } catch (IllegalArgumentException | JSONException | SecurityException ignored) {
            // An invalid message or blocked notification is reported by the result code.
        }
    }
}

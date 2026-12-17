package app.qingping.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            // The system binds enabled accessibility services. This records its startup signal.
            new ProtectionSettings(context).noteBoot(context);
        }
    }
}

package org.atanos.mobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class AtanBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;

        android.content.SharedPreferences owner =
            context.getSharedPreferences("atan_owner_account", Context.MODE_PRIVATE);
        boolean enabled = owner.getBoolean("owner_created", false)
            && owner.getBoolean("atan_service_auto_start", true);
        if (enabled) {
            AtanService.start(context);
            try {
                String controlPackage = context.getPackageManager()
                        .getLaunchIntentForPackage("org.atanos.controlcenter") != null
                        ? "org.atanos.controlcenter" : "org.atanos.controlcenter.test";
                Intent gateway = new Intent();
                gateway.setClassName(controlPackage, "org.atanos.controlcenter.EmbeddedServerService");
                if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(gateway);
                else context.startService(gateway);
            } catch (Exception error) {
                android.util.Log.w("ATAN_BOOT", "Central HTTPS gateway could not start during boot", error);
            }
        }
    }
}

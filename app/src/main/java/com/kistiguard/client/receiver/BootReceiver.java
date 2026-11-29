package com.kistiguard.client.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import com.kistiguard.client.service.HeartbeatService;
import com.kistiguard.client.ui.LockScreenActivity;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            // Restart background heartbeat service after reboot
            try {
                Intent serviceIntent = new Intent(context, HeartbeatService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent);
                } else {
                    context.startService(serviceIntent);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }

            SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
            boolean isLocked = prefs.getBoolean("is_locked", false);

            if (isLocked) {
                // If phone was locked before restart, launch lock screen immediately
                Intent lockIntent = new Intent(context, LockScreenActivity.class);
                lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                try {
                    context.startActivity(lockIntent);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
    }
}

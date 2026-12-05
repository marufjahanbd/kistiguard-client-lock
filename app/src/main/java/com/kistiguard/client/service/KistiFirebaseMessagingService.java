package com.kistiguard.client.service;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import com.kistiguard.client.receiver.KistiDeviceAdminReceiver;
import com.kistiguard.client.ui.LockScreenActivity;
import com.kistiguard.client.ui.PromoPopupActivity;

import java.util.Map;

public class KistiFirebaseMessagingService extends FirebaseMessagingService {

    private static final String TAG = "KistiFirebaseMsg";
    // Debounce lock commands from FCM to prevent duplicate lockNow() calls
    private static volatile long lastFcmLockTime = 0;
    private static final long FCM_LOCK_DEBOUNCE_MS = 3000; // 3 seconds debounce

    @Override
    public void onMessageReceived(RemoteMessage remoteMessage) {
        super.onMessageReceived(remoteMessage);

        Map<String, String> data = remoteMessage.getData();
        if (data.containsKey("command")) {
            String command = data.get("command");
            String message = data.get("message");
            String shopPhone = data.get("dealer_phone");
            String shopName = data.get("dealer_shop");
            String lockImageUrl = data.get("lock_image_url");

            Log.d(TAG, "FCM command received: " + command);

            SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName adminComponent = new ComponentName(this, KistiDeviceAdminReceiver.class);

            if ("LOCK".equalsIgnoreCase(command)) {
                handleLockCommand(data, prefs, dpm, adminComponent, message, shopPhone, shopName, lockImageUrl);

            } else if ("UNLOCK".equalsIgnoreCase(command)) {
                handleUnlockCommand(prefs);

            } else if ("REBOOT".equalsIgnoreCase(command)) {
                handleReboot(dpm, adminComponent);

            } else if ("ALARM".equalsIgnoreCase(command)) {
                triggerLoudAlarm();

            } else if ("REMOVE_LOCK".equalsIgnoreCase(command)) {
                handleRemoveLock(prefs);

            } else if ("CAMERA_BLOCK".equalsIgnoreCase(command)) {
                handleCameraBlock(dpm, adminComponent);

            } else if ("VOLUME_LOCK".equalsIgnoreCase(command)) {
                handleVolumeLock();

            } else if ("PROMO_POPUP".equalsIgnoreCase(command) || "ADVERTISEMENT".equalsIgnoreCase(command)) {
                handlePromoPopup(data);

            } else if ("HIDE_ICON".equalsIgnoreCase(command)) {
                toggleLauncherIcon(false);

            } else if ("SHOW_ICON".equalsIgnoreCase(command)) {
                toggleLauncherIcon(true);

            } else if ("RELEASE".equalsIgnoreCase(command)) {
                handleRelease(prefs, dpm, adminComponent);
            }
        }
    }

    private void handleLockCommand(Map<String, String> data, SharedPreferences prefs,
                                   DevicePolicyManager dpm, ComponentName adminComponent,
                                   String message, String shopPhone, String shopName, String lockImageUrl) {
        // Debounce: prevent multiple lock commands from FCM within short time window
        long now = System.currentTimeMillis();
        if (now - lastFcmLockTime < FCM_LOCK_DEBOUNCE_MS) {
            Log.d(TAG, "FCM lock command debounced - ignoring duplicate");
            return;
        }
        lastFcmLockTime = now;

        // Save lock state locally (for offline persistence)
        SharedPreferences.Editor editor = prefs.edit()
                .putBoolean("is_locked", true)
                .putString("lock_message", message != null ? message : "আপনার কিস্তি বকেয়া রয়েছে! অবিলম্বে দোকানে যোগাযোগ করে বকেয়া পরিশোধ করুন।")
                .putString("shop_phone", shopPhone != null ? shopPhone : "01700000000")
                .putString("shop_name", shopName != null ? shopName : "মোবাইল শপ");

        if (lockImageUrl != null) {
            editor.putString("lock_image_url", lockImageUrl);
        }
        editor.apply();

        // 1. Force hardware screen lock via DevicePolicyManager (only if not already locked)
        if (dpm != null && dpm.isAdminActive(adminComponent)) {
            try {
                dpm.lockNow();
            } catch (Exception e) {
                Log.e(TAG, "dpm.lockNow() failed: " + e.getMessage());
            }
        }

        // 2. Launch persistent Fullscreen Lock Activity
        Intent lockIntent = new Intent(this, LockScreenActivity.class);
        lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(lockIntent);
    }

    private void handleUnlockCommand(SharedPreferences prefs) {
        // Unlock phone
        prefs.edit()
                .putBoolean("is_locked", false)
                .remove("lock_message")
                .apply();

        // Send broadcast to close LockActivity if open
        Intent unlockBroadcast = new Intent("com.kistiguard.ACTION_UNLOCK");
        unlockBroadcast.setPackage(getPackageName());
        sendBroadcast(unlockBroadcast);
    }

    private void handleReboot(DevicePolicyManager dpm, ComponentName adminComponent) {
        // Reboot Device Command
        if (dpm != null && dpm.isAdminActive(adminComponent)) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    dpm.reboot(adminComponent);
                }
            } catch (Exception e) {
                Log.e(TAG, "Reboot failed: " + e.getMessage());
            }
        }
    }

    private void triggerLoudAlarm() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            }
            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) {
                alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            }
            Ringtone r = RingtoneManager.getRingtone(getApplicationContext(), alarmUri);
            if (r != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    AudioAttributes aa = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build();
                    r.setAudioAttributes(aa);
                }
                r.play();
            }
        } catch (Exception e) {
            Log.e(TAG, "Alarm failed: " + e.getMessage());
        }
    }

    private void handleRemoveLock(SharedPreferences prefs) {
        // Temporarily dismiss lock screen
        prefs.edit().putBoolean("is_locked", false).apply();
        Intent unlockBroadcast = new Intent("com.kistiguard.ACTION_UNLOCK");
        unlockBroadcast.setPackage(getPackageName());
        sendBroadcast(unlockBroadcast);
    }

    private void handleCameraBlock(DevicePolicyManager dpm, ComponentName adminComponent) {
        // Toggle hardware camera restriction
        if (dpm != null && dpm.isAdminActive(adminComponent)) {
            try {
                boolean isDisabled = dpm.getCameraDisabled(adminComponent);
                dpm.setCameraDisabled(adminComponent, !isDisabled);
            } catch (Exception e) {
                Log.e(TAG, "Camera block failed: " + e.getMessage());
            }
        }
    }

    private void handleVolumeLock() {
        // Prevent muting / maximize volume
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_RING, am.getStreamMaxVolume(AudioManager.STREAM_RING), 0);
            }
        } catch (Exception e) {
            Log.e(TAG, "Volume lock failed: " + e.getMessage());
        }
    }

    private void handlePromoPopup(Map<String, String> data) {
        // Interactive 5-Second Promotional Ad Popup with 'X' button & Auto Dismiss
        try {
            Intent promoIntent = new Intent(this, PromoPopupActivity.class);
            promoIntent.putExtra("title", data.get("title"));
            promoIntent.putExtra("message", data.get("message"));
            promoIntent.putExtra("image_url", data.get("image_url"));
            promoIntent.putExtra("dealer_shop", data.get("dealer_shop"));
            promoIntent.putExtra("dealer_phone", data.get("dealer_phone"));
            promoIntent.putExtra("duration", data.get("duration"));
            promoIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(promoIntent);
        } catch (Exception e) {
            Log.e(TAG, "Promo popup failed: " + e.getMessage());
        }
    }

    private void handleRelease(SharedPreferences prefs, DevicePolicyManager dpm, ComponentName adminComponent) {
        // Permanent Release on full installment completion
        prefs.edit()
                .putBoolean("is_locked", false)
                .putBoolean("is_released", true)
                .remove("lock_message")
                .apply();

        // Restore launcher icon on full payoff
        toggleLauncherIcon(true);

        Intent unlockBroadcast = new Intent("com.kistiguard.ACTION_UNLOCK");
        unlockBroadcast.setPackage(getPackageName());
        sendBroadcast(unlockBroadcast);
    }

    private void toggleLauncherIcon(boolean visible) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            ComponentName componentName = new ComponentName(this, com.kistiguard.client.ui.MainActivity.class);
            int newState = visible
                    ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            pm.setComponentEnabledSetting(componentName, newState, android.content.pm.PackageManager.DONT_KILL_APP);
        } catch (Exception e) {
            Log.e(TAG, "Toggle launcher icon failed: " + e.getMessage());
        }
    }

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        // Save FCM token and send to Laravel backend via Handshake API
        SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        prefs.edit().putString("fcm_token", token).apply();
        Log.d(TAG, "New FCM token received, sending handshake...");
        ApiClient.sendHandshake(getApplicationContext());
    }
}
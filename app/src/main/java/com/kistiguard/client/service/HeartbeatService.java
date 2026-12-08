package com.kistiguard.client.service;

import android.Manifest;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.kistiguard.client.BuildConfig;
import com.kistiguard.client.KistiGuardApp;
import com.kistiguard.client.ui.LockScreenActivity;

public class HeartbeatService extends Service {

    private static final String TAG = "HeartbeatService";
    private Handler handler;
    private Runnable runnable;
    private boolean isRunning = false;

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());

        Notification notification = new NotificationCompat.Builder(this, KistiGuardApp.CHANNEL_ID)
            .setContentTitle("Device Protection Engine")
            .setContentText("KistiGuard security monitor active")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(101, notification);
            }
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed: " + e.getMessage());
        }

        // Initial handshake to sync FCM token and device state immediately
        ApiClient.sendHandshake(getApplicationContext());

        // Use configurable interval from BuildConfig (default 30 seconds)
        final long checkIntervalMs = BuildConfig.HEARTBEAT_INTERVAL_SECONDS * 1000L;

        runnable = new Runnable() {
            @Override
            public void run() {
                if (isRunning) return; // Prevent overlapping executions
                isRunning = true;

                checkLockStatus();
                pingServerHeartbeat();

                isRunning = false;
                if (handler != null && runnable != null) {
                    handler.postDelayed(this, checkIntervalMs);
                }
            }
        };
        handler.post(runnable);
    }

    private void checkLockStatus() {
        SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        boolean isLocked = prefs.getBoolean("is_locked", false);

        // Anti-BROM/EDL Detection
        if (isTamperDetected()) {
            Log.w(TAG, "Tamper detected! Forcing lock.");
            isLocked = true;
            ApiClient.sendTamperAlert(getApplicationContext(), "BROM/EDL_MODE_DETECTED");
        }

        if (isLocked) {
            Intent lockIntent = new Intent(this, LockScreenActivity.class);
            lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try {
                startActivity(lockIntent);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start LockScreenActivity: " + e.getMessage());
            }
        }
    }

    private boolean isTamperDetected() {
        // Check common system properties for BROM/EDL/Fastboot indicators
        String[] props = {"ro.boot.mode", "ro.boot.flash.locked", "sys.usb.config"};
        for (String prop : props) {
            String val = getSystemProperty(prop);
            if (val != null && (val.contains("brom") || val.contains("edl") || val.contains("fastboot"))) {
                return true;
            }
        }
        return false;
    }

    private String getSystemProperty(String key) {
        try {
            Class<?> clazz = Class.forName("android.os.SystemProperties");
            return (String) clazz.getMethod("get", String.class).invoke(null, key);
        } catch (Exception e) {
            return null;
        }
    }

    private void pingServerHeartbeat() {
        Double lat = null;
        Double lng = null;

        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                if (lm != null) {
                    Location loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                    if (loc == null) {
                        loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    }
                    if (loc != null) {
                        lat = loc.getLatitude();
                        lng = loc.getLongitude();
                    }
                }
            }
        } catch (Exception ignored) {}

        ApiClient.sendHeartbeat(getApplicationContext(), lat, lng);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY; // Auto-restart if killed by system
    }

    @Override
    public android.os.IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (handler != null && runnable != null) {
            handler.removeCallbacks(runnable);
        }
    }
}
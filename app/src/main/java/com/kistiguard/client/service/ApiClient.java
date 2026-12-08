package com.kistiguard.client.service;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import com.kistiguard.client.BuildConfig;
import com.kistiguard.client.receiver.KistiDeviceAdminReceiver;
import com.kistiguard.client.ui.LockScreenActivity;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class ApiClient {

    private static final String TAG = "KistiGuardAPI";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    // Use BuildConfig for configurable BASE_URL (set in build.gradle)
    private static final String BASE_URL = BuildConfig.BASE_URL;

    // Track lock state to prevent duplicate lockNow() calls
    private static volatile boolean isLockCommandInProgress = false;
    private static volatile long lastLockCommandTime = 0;
    private static final long LOCK_COMMAND_DEBOUNCE_MS = 2000; // 2 seconds debounce

    private static final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(BuildConfig.OKHTTP_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(BuildConfig.OKHTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(BuildConfig.OKHTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build();

    public static String getDeviceImei(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        String saved = prefs.getString("device_imei", "");
        if (saved != null && !saved.isEmpty()) {
            return saved;
        }
        String androidId = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        return androidId != null ? androidId : "";
    }

    public static void sendHandshake(final Context context) {
        String imei = getDeviceImei(context);
        if (imei.isEmpty()) {
            Log.w(TAG, "Handshake skipped: IMEI is empty");
            return;
        }

        SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        String fcmToken = prefs.getString("fcm_token", "");

        try {
            JSONObject payload = new JSONObject();
            payload.put("imei", imei);
            if (!fcmToken.isEmpty()) {
                payload.put("fcm_token", fcmToken);
            }
            payload.put("brand", Build.MANUFACTURER != null ? Build.MANUFACTURER : Build.BRAND);
            payload.put("model", Build.MODEL != null ? Build.MODEL : "Android");
            payload.put("android_version", "Android " + Build.VERSION.RELEASE);

            RequestBody body = RequestBody.create(payload.toString(), JSON);
            Request request = new Request.Builder()
                    .url(BASE_URL + "/handshake")
                    .post(body)
                    .addHeader("Accept", "application/json")
                    .build();

            // Execute with retry logic
            executeWithRetry(context, request, "Handshake", new ApiCallback() {
                @Override
                public void onSuccess(Context ctx, JSONObject json) {
                    handleServerResponse(ctx, json);
                }

                @Override
                public void onFailure(Context ctx, String error) {
                    Log.w(TAG, "Handshake failed: " + error);
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "Handshake build error: " + e.getMessage());
        }
    }

    public static void sendHeartbeat(final Context context, Double latitude, Double longitude) {
        String imei = getDeviceImei(context);
        if (imei.isEmpty()) {
            Log.w(TAG, "Heartbeat skipped: IMEI is empty");
            return;
        }

        try {
            SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
            String fcmToken = prefs.getString("fcm_token", "");

            JSONObject payload = new JSONObject();
            payload.put("imei", imei);
            if (!fcmToken.isEmpty()) {
                payload.put("fcm_token", fcmToken);
            }
            if (latitude != null && longitude != null) {
                payload.put("latitude", latitude);
                payload.put("longitude", longitude);
            }

            RequestBody body = RequestBody.create(payload.toString(), JSON);
            Request request = new Request.Builder()
                    .url(BASE_URL + "/heartbeat")
                    .post(body)
                    .addHeader("Accept", "application/json")
                    .build();

            executeWithRetry(context, request, "Heartbeat", new ApiCallback() {
                @Override
                public void onSuccess(Context ctx, JSONObject json) {
                    handleServerResponse(ctx, json);
                }

                @Override
                public void onFailure(Context ctx, String error) {
                    Log.w(TAG, "Heartbeat failed: " + error);
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "Heartbeat build error: " + e.getMessage());
        }
    }

    /**
     * Execute request with exponential backoff retry logic
     */
    private static void executeWithRetry(final Context context, final Request request,
                                         final String operationName, final ApiCallback callback) {
        final int maxRetries = 3;
        final long baseDelayMs = 1000; // 1 second base delay

        executeAttempt(context, request, operationName, callback, 0, maxRetries, baseDelayMs);
    }

    private static void executeAttempt(final Context context, final Request request,
                                       final String operationName, final ApiCallback callback,
                                       int attempt, int maxRetries, long baseDelayMs) {
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (attempt < maxRetries - 1) {
                    long delay = baseDelayMs * (1L << attempt); // Exponential backoff: 1s, 2s, 4s
                    Log.w(TAG, operationName + " attempt " + (attempt + 1) + " failed: " + e.getMessage()
                        + ". Retrying in " + delay + "ms...");
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    executeAttempt(context, request, operationName, callback, attempt + 1, maxRetries, baseDelayMs);
                } else {
                    Log.e(TAG, operationName + " failed after " + maxRetries + " attempts: " + e.getMessage());
                    callback.onFailure(context, e.getMessage());
                }
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try {
                    String respStr = response.body() != null ? response.body().string() : "";
                    if (response.isSuccessful() && !respStr.isEmpty()) {
                        JSONObject json = new JSONObject(respStr);
                        callback.onSuccess(context, json);
                    } else {
                        Log.w(TAG, operationName + " returned " + response.code() + ": " + respStr);
                        if (attempt < maxRetries - 1) {
                            long delay = baseDelayMs * (1L << attempt);
                            Thread.sleep(delay);
                            executeAttempt(context, request, operationName, callback, attempt + 1, maxRetries, baseDelayMs);
                        } else {
                            callback.onFailure(context, "Server returned " + response.code());
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, operationName + " parse error: " + e.getMessage());
                    callback.onFailure(context, "Parse error: " + e.getMessage());
                } finally {
                    response.close();
                }
            }
        });
    }

    /**
     * Handle server response for both handshake and heartbeat
     * Centralized lock state handling to prevent duplicate lockNow() calls
     */
    private static void handleServerResponse(Context context, JSONObject json) {
        String lockStatus = json.optString("lock_status", "unlocked");
        String lockMessage = json.optString("lock_message", "");
        String lockImageUrl = json.isNull("lock_image_url") ? null : json.optString("lock_image_url", null);
        String offlineCode = json.optString("offline_unlock_code", "");
        String shopName = json.optString("shop_name", "");
        String shopPhone = json.optString("shop_phone", "");

        SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        if (!offlineCode.isEmpty()) editor.putString("offline_unlock_code", offlineCode);
        if (!shopName.isEmpty()) editor.putString("shop_name", shopName);
        if (!shopPhone.isEmpty()) editor.putString("shop_phone", shopPhone);
        editor.apply();

        applyServerLockState(context, lockStatus, lockMessage, lockImageUrl);
    }

    /**
     * Apply server lock state with debouncing to prevent duplicate lockNow() calls
     */
    private static void applyServerLockState(Context context, String lockStatus, String lockMessage, String lockImageUrl) {
        if ("locked".equalsIgnoreCase(lockStatus)) {
            // Debounce: prevent multiple lock commands within short time window
            long now = System.currentTimeMillis();
            if (isLockCommandInProgress || (now - lastLockCommandTime < LOCK_COMMAND_DEBOUNCE_MS)) {
                Log.d(TAG, "Lock command debounced - ignoring duplicate");
                return;
            }

            isLockCommandInProgress = true;
            lastLockCommandTime = now;

            try {
                SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
                boolean wasLocked = prefs.getBoolean("is_locked", false);

                SharedPreferences.Editor editor = prefs.edit().putBoolean("is_locked", true);
                if (lockMessage != null && !lockMessage.isEmpty() && !"null".equals(lockMessage)) {
                    editor.putString("lock_message", lockMessage);
                }
                if (lockImageUrl != null && !lockImageUrl.isEmpty() && !"null".equals(lockImageUrl)) {
                    editor.putString("lock_image_url", lockImageUrl);
                }
                editor.apply();

                if (!wasLocked) {
                    // Only call lockNow() if not already locked
                    DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                    ComponentName admin = new ComponentName(context, KistiDeviceAdminReceiver.class);
                    if (dpm != null && dpm.isAdminActive(admin)) {
                        try {
                            dpm.lockNow();
                        } catch (Exception ignored) {}
                    }
                }

                // Launch lock screen activity
                Intent lockIntent = new Intent(context, LockScreenActivity.class);
                lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                context.startActivity(lockIntent);

            } finally {
                isLockCommandInProgress = false;
            }

        } else if ("unlocked".equalsIgnoreCase(lockStatus)) {
            SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
            boolean wasLocked = prefs.getBoolean("is_locked", false);

            if (wasLocked) {
                prefs.edit()
                        .putBoolean("is_locked", false)
                        .remove("lock_message")
                        .apply();
            }

            Intent unlockBroadcast = new Intent("com.kistiguard.ACTION_UNLOCK");
            unlockBroadcast.setPackage(context.getPackageName());
            context.sendBroadcast(unlockBroadcast);
        }
    }

    public static void sendTamperAlert(final Context context, String tamperReason) {
        String imei = getDeviceImei(context);
        if (imei.isEmpty()) return;

        try {
            JSONObject payload = new JSONObject();
            payload.put("imei", imei);
            payload.put("reason", tamperReason);
            payload.put("timestamp", System.currentTimeMillis());

            RequestBody body = RequestBody.create(payload.toString(), JSON);
            Request request = new Request.Builder()
                    .url(BASE_URL + "/tamper-alert")
                    .post(body)
                    .addHeader("Accept", "application/json")
                    .build();

            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    Log.w(TAG, "Tamper alert failed: " + e.getMessage());
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    response.close();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Tamper alert build error: " + e.getMessage());
        }
    }

    // Callback interface for async API responses
    private interface ApiCallback {
        void onSuccess(Context context, JSONObject json);
        void onFailure(Context context, String error);
    }
}
package com.kistiguard.client.service;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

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
    private static final String BASE_URL = "https://kistiguard.bartamanict.com/api/client";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private static final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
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
        if (imei.isEmpty()) return;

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

            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    Log.e(TAG, "Handshake failed: " + e.getMessage());
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    try {
                        String respStr = response.body() != null ? response.body().string() : "";
                        if (response.isSuccessful() && !respStr.isEmpty()) {
                            JSONObject json = new JSONObject(respStr);
                            String lockStatus = json.optString("lock_status", "unlocked");
                            String lockMessage = json.optString("lock_message", "");
                            String offlineCode = json.optString("offline_unlock_code", "");
                            String shopName = json.optString("shop_name", "");
                            String shopPhone = json.optString("shop_phone", "");

                            SharedPreferences.Editor editor = prefs.edit();
                            if (!offlineCode.isEmpty()) editor.putString("offline_unlock_code", offlineCode);
                            if (!shopName.isEmpty()) editor.putString("shop_name", shopName);
                            if (!shopPhone.isEmpty()) editor.putString("shop_phone", shopPhone);
                            editor.apply();

                            applyServerLockState(context, lockStatus, lockMessage, null);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Handshake parse error: " + e.getMessage());
                    } finally {
                        response.close();
                    }
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Handshake build error: " + e.getMessage());
        }
    }

    public static void sendHeartbeat(final Context context, Double latitude, Double longitude) {
        String imei = getDeviceImei(context);
        if (imei.isEmpty()) return;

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

            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    Log.e(TAG, "Heartbeat failed: " + e.getMessage());
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    try {
                        String respStr = response.body() != null ? response.body().string() : "";
                        if (response.isSuccessful() && !respStr.isEmpty()) {
                            JSONObject json = new JSONObject(respStr);
                            String lockStatus = json.optString("lock_status", "unlocked");
                            String lockMessage = json.optString("lock_message", "");
                            String lockImageUrl = json.isNull("lock_image_url") ? null : json.optString("lock_image_url", null);
                            String offlineCode = json.optString("offline_unlock_code", "");
                            String shopName = json.optString("shop_name", "");
                            String shopPhone = json.optString("shop_phone", "");

                            SharedPreferences.Editor editor = prefs.edit();
                            if (!offlineCode.isEmpty()) editor.putString("offline_unlock_code", offlineCode);
                            if (!shopName.isEmpty()) editor.putString("shop_name", shopName);
                            if (!shopPhone.isEmpty()) editor.putString("shop_phone", shopPhone);
                            editor.apply();

                            applyServerLockState(context, lockStatus, lockMessage, lockImageUrl);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Heartbeat parse error: " + e.getMessage());
                    } finally {
                        response.close();
                    }
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Heartbeat build error: " + e.getMessage());
        }
    }

    private static void applyServerLockState(Context context, String lockStatus, String lockMessage, String lockImageUrl) {
        SharedPreferences prefs = context.getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        boolean wasLocked = prefs.getBoolean("is_locked", false);

        if ("locked".equalsIgnoreCase(lockStatus)) {
            SharedPreferences.Editor editor = prefs.edit().putBoolean("is_locked", true);
            if (lockMessage != null && !lockMessage.isEmpty() && !"null".equals(lockMessage)) {
                editor.putString("lock_message", lockMessage);
            }
            if (lockImageUrl != null && !lockImageUrl.isEmpty() && !"null".equals(lockImageUrl)) {
                editor.putString("lock_image_url", lockImageUrl);
            }
            editor.apply();

            if (!wasLocked) {
                DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                ComponentName admin = new ComponentName(context, KistiDeviceAdminReceiver.class);
                if (dpm != null && dpm.isAdminActive(admin)) {
                    try {
                        dpm.lockNow();
                    } catch (Exception ignored) {}
                }
            }

            Intent lockIntent = new Intent(context, LockScreenActivity.class);
            lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(lockIntent);

        } else if ("unlocked".equalsIgnoreCase(lockStatus)) {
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
}

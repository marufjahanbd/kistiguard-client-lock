package com.kistiguard.client.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.kistiguard.client.R;
import com.kistiguard.client.receiver.KistiDeviceAdminReceiver;
import com.kistiguard.client.BuildConfig;
import com.kistiguard.client.service.ApiClient;
import com.kistiguard.client.service.HeartbeatService;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQUEST_CODE_ENABLE_ADMIN = 1001;
    private static final int REQUEST_CODE_OVERLAY = 1002;
    private static final int REQUEST_CODE_PERMISSIONS = 1003;

    private ImageView ivDeviceQr;
    private TextView tvDeviceBrandModel;
    private TextView tvDeviceId;
    private TextView tvDeviceOs;
    private TextView tvAdminStatus;
    private Button btnActivateAdmin;
    private Button btnActivateOverlay;
    private Button btnHideAndProtect;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        boolean isEnrolled = prefs.getBoolean("is_enrolled", false);

        // If device is already enrolled and stealth active, keep icon hidden and finish
        if (isEnrolled) {
            startHeartbeatService();
            syncFcmAndHandshake();
            hideLauncherIcon();
            finish();
            return;
        }

        setContentView(R.layout.activity_main);

        ivDeviceQr = findViewById(R.id.ivDeviceQr);
        tvDeviceBrandModel = findViewById(R.id.tvDeviceBrandModel);
        tvDeviceId = findViewById(R.id.tvDeviceId);
        tvDeviceOs = findViewById(R.id.tvDeviceOs);
        tvAdminStatus = findViewById(R.id.tvAdminStatus);
        btnActivateAdmin = findViewById(R.id.btnActivateAdmin);
        btnActivateOverlay = findViewById(R.id.btnActivateOverlay);
        btnHideAndProtect = findViewById(R.id.btnHideAndProtect);

        requestRequiredPermissions();
        initDevicePairingQr();
        checkAdminStatus();
        syncFcmAndHandshake();
        startHeartbeatService();

        btnActivateAdmin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptDeviceAdmin();
            }
        });

        btnActivateOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptOverlayPermission();
            }
        });

        btnHideAndProtect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                completeEnrollment();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkAdminStatus();
    }

    private void requestRequiredPermissions() {
        List<String> needed = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CALL_PHONE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQUEST_CODE_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            initDevicePairingQr();
            syncFcmAndHandshake();
        }
    }

    private void syncFcmAndHandshake() {
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (task.isSuccessful() && task.getResult() != null) {
                    String token = task.getResult();
                    SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
                    prefs.edit().putString("fcm_token", token).apply();
                }
                ApiClient.sendHandshake(getApplicationContext());
            });
        } catch (Exception e) {
            ApiClient.sendHandshake(getApplicationContext());
        }
    }

    /**
     * Inspect phone hardware and render pairing QR Code
     */
    @SuppressLint("HardwareIds")
    private void initDevicePairingQr() {
        String brand = capitalize(Build.MANUFACTURER != null ? Build.MANUFACTURER : Build.BRAND);
        String model = Build.MODEL != null ? Build.MODEL : "Android Device";
        String os = "Android " + Build.VERSION.RELEASE;

        String deviceId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        String imei1 = deviceId;
        String imei2 = "";

        // Attempt Telephony IMEI if permission or privileged access exists
        try {
            TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    String primaryImei = tm.getImei(0);
                    if (primaryImei != null && !primaryImei.isEmpty()) {
                        imei1 = primaryImei;
                    }
                    String secondaryImei = tm.getImei(1);
                    if (secondaryImei != null && !secondaryImei.isEmpty()) {
                        imei2 = secondaryImei;
                    }
                } else {
                    String devId = tm.getDeviceId();
                    if (devId != null && !devId.isEmpty()) {
                        imei1 = devId;
                    }
                }
            }
        } catch (Exception ignored) {}

        // Persist device identifier so HeartbeatService & Handshake use the exact same ID
        SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        prefs.edit().putString("device_imei", imei1).apply();

        tvDeviceBrandModel.setText("মডেল: " + brand + " " + model);
        tvDeviceId.setText("IMEI / ID: " + imei1);
        tvDeviceOs.setText("অ্যান্ড্রয়েড: " + os);

        // Build Payload JSON for Dealer App Auto-Fill
        try {
            JSONObject json = new JSONObject();
            json.put("type", "kistiguard_device");
            json.put("brand", brand);
            json.put("model", model);
            json.put("imei_1", imei1);
            if (imei2 != null && !imei2.isEmpty()) {
                json.put("imei_2", imei2);
            }
            json.put("os", os);
            json.put("android_id", deviceId);

            generateQrBitmap(json.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void generateQrBitmap(String content) {
        try {
            QRCodeWriter writer = new QRCodeWriter();
            BitMatrix bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, 512, 512);
            int width = bitMatrix.getWidth();
            int height = bitMatrix.getHeight();
            Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
            for (int x = 0; x < width; x++) {
                for (int y = 0; y < height; y++) {
                    bmp.setPixel(x, y, bitMatrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            ivDeviceQr.setImageBitmap(bmp);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void checkAdminStatus() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName adminComponent = new ComponentName(this, KistiDeviceAdminReceiver.class);
        boolean adminOk = (dpm != null && dpm.isAdminActive(adminComponent));
        boolean overlayOk = (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) || Settings.canDrawOverlays(this);

        btnActivateAdmin.setVisibility(adminOk ? View.GONE : View.VISIBLE);
        btnActivateOverlay.setVisibility(overlayOk ? View.GONE : View.VISIBLE);

        if (adminOk && overlayOk) {
            tvAdminStatus.setText("✅ সব পারমিশন সক্রিয় রয়েছে (সফল)");
            tvAdminStatus.setTextColor(Color.parseColor("#10b981"));
        } else if (!adminOk) {
            tvAdminStatus.setText("⚠️ ডিভাইস অ্যাডমিন পারমিশন প্রয়োজন");
            tvAdminStatus.setTextColor(Color.parseColor("#f59e0b"));
        } else {
            tvAdminStatus.setText("⚠️ স্ক্রিন ওভারলে পারমিশন প্রয়োজন");
            tvAdminStatus.setTextColor(Color.parseColor("#f59e0b"));
        }
    }

    private void promptDeviceAdmin() {
        ComponentName adminComponent = new ComponentName(this, KistiDeviceAdminReceiver.class);
        Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent);
        intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "KistiGuard ডিভাইস প্রোটেকশন সক্রিয় করতে ডিভাইস অ্যাডমিন পারমিশন দিন।");
        startActivityForResult(intent, REQUEST_CODE_ENABLE_ADMIN);
    }

    private void promptOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "অনুগ্রহ করে 'Allow display over other apps' চালু করুন", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQUEST_CODE_OVERLAY);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_ENABLE_ADMIN || requestCode == REQUEST_CODE_OVERLAY) {
            checkAdminStatus();
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName adminComponent = new ComponentName(this, KistiDeviceAdminReceiver.class);
            if (requestCode == REQUEST_CODE_ENABLE_ADMIN && dpm != null && dpm.isAdminActive(adminComponent)) {
                applyAntiTamperPolicies(dpm, adminComponent);
                Toast.makeText(this, "ডিভাইস অ্যাডমিন সক্রিয় হয়েছে!", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void completeEnrollment() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName adminComponent = new ComponentName(this, KistiDeviceAdminReceiver.class);

        if (dpm != null && !dpm.isAdminActive(adminComponent)) {
            promptDeviceAdmin();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            promptOverlayPermission();
            return;
        }

        applyAntiTamperPolicies(dpm, adminComponent);
        checkAndBlockBootloaderTamper();
        startHeartbeatService();
        syncFcmAndHandshake();

        SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
        prefs.edit().putBoolean("is_enrolled", true).apply();

        Toast.makeText(this, "🔒 কিস্তি প্রোটেকশন সক্রিয় করা হয়েছে। আইকন হাইড হচ্ছে...", Toast.LENGTH_LONG).show();
        hideLauncherIcon();
        finish();
    }

    private void startHeartbeatService() {
        try {
            Intent serviceIntent = new Intent(this, HeartbeatService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void applyAntiTamperPolicies(DevicePolicyManager dpm, ComponentName adminComponent) {
        if (dpm == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && dpm.isDeviceOwnerApp(getPackageName())) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_FACTORY_RESET);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_SAFE_BOOT);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_MODIFY_ACCOUNTS);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_REMOVE_USER);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_ADD_USER);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_TETHERING);
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_AIRPLANE_MODE);
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_WIFI);
                    dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_DATE_TIME);
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    dpm.setUninstallBlocked(adminComponent, getPackageName(), true);
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setKeyguardDisabled(adminComponent, true);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void checkAndBlockBootloaderTamper() {
        try {
            String bootState = getSystemProperty("ro.boot.verifiedbootstate");
            String flashLocked = getSystemProperty("ro.boot.flash.locked");
            
            if (("orange".equalsIgnoreCase(bootState) || "0".equals(flashLocked))) {
                // Bootloader unlocked or custom ROM detected!
                SharedPreferences prefs = getSharedPreferences("kistiguard_prefs", Context.MODE_PRIVATE);
                prefs.edit().putBoolean("is_locked", true).putInt("tamper_detected", 1).apply();
                ApiClient.sendTamperAlert(getApplicationContext(), "BOOTLOADER_UNLOCKED_OR_CUSTOM_ROM");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private String getSystemProperty(String key) {
        try {
            Class<?> clazz = Class.forName("android.os.SystemProperties");
            return (String) clazz.getMethod("get", String.class).invoke(null, key);
        } catch (Exception e) {
            return null;
        }
    }

    private void hideLauncherIcon() {
        try {
            PackageManager pm = getPackageManager();
            ComponentName componentName = new ComponentName(this, MainActivity.class);
            pm.setComponentEnabledSetting(
                componentName,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            );
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private String capitalize(String str) {
        if (str == null || str.isEmpty()) return "";
        return Character.toUpperCase(str.charAt(0)) + str.substring(1).toLowerCase();
    }
}

package org.atanos.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.database.Cursor;
import android.net.Uri;
import android.content.Intent;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.Messenger;
import android.os.Message;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.util.Base64;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import androidx.core.app.NotificationCompat;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.security.SecureRandom;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public final class AtanService extends Service {
    public static final String ACTION_START = "org.atanos.mobile.action.START_ATAN";
    public static final String ACTION_STOP = "org.atanos.mobile.action.STOP_ATAN";
    public static final String ACTION_START_KERNEL = "org.atanos.mobile.action.START_KERNEL";
    public static final String ACTION_STOP_KERNEL = "org.atanos.mobile.action.STOP_KERNEL";
    private static final String CHANNEL = "atan_runtime";
    private static final int NOTIFICATION_ID = 7401;
    private static final int API_PORT = 8765;
    private static final String EXTRA_OWNER_TOKEN = "owner_token";


    public static final int MSG_GET_STATUS = 1;
    public static final int MSG_START_KERNEL = 2;
    public static final int MSG_STOP_KERNEL = 3;
    /** First-owner setup is available only through this signature-protected Binder channel. */
    public static final int MSG_BOOTSTRAP_OWNER = 4;

    private final Messenger managementMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            if (msg.what != MSG_GET_STATUS && msg.what != MSG_START_KERNEL
                    && msg.what != MSG_STOP_KERNEL && msg.what != MSG_BOOTSTRAP_OWNER) {
                super.handleMessage(msg);
                return;
            }
            final int command = msg.what;
            final Messenger replyTo = msg.replyTo;
            final Bundle request = msg.getData() == null ? Bundle.EMPTY : msg.getData();
            final String ownerToken = request.getString("owner_token");
            new Thread(() -> {
                Bundle result;
                if (command == MSG_BOOTSTRAP_OWNER) {
                    // The Binder endpoint is exported only with the signature-level MANAGE_ATAN
                    // permission. Keep the bootstrap secret inside this service and send it
                    // only to the loopback API, never to the LAN HTTPS gateway or a client app.
                    result = bootstrapFirstOwner(request);
                } else {
                    result = new Bundle();
                    if (!verifyOwnerToken(ownerToken)) {
                        result.putString("result", "رفضت خدمة ATAN الأمر: جلسة المالك غير صالحة.");
                        result.putBoolean("authorized", false);
                    } else {
                        result.putBoolean("authorized", true);
                        android.content.SharedPreferences prefs =
                                getSharedPreferences("atan_runtime", MODE_PRIVATE);
                        if (command == MSG_START_KERNEL) {
                            startKernelRuntime();
                            result.putString("result", "تم قبول أمر المالك لتشغيل النواة");
                        } else if (command == MSG_STOP_KERNEL) {
                            stopKernelRuntime();
                            result.putString("result", "تم قبول أمر المالك لإيقاف النواة");
                        } else {
                            result.putBoolean("service_running", prefs.getBoolean("service_running", false));
                            result.putString("service_state", prefs.getString("service_state", "غير معروف"));
                            result.putString("api_state", prefs.getString("api_state", "غير معروف"));
                            result.putString("kernel_state", prefs.getString("kernel_state", "غير معروف"));
                            result.putString("kernel_log", prefs.getString("kernel_log", ""));
                            result.putBoolean("authorized", true);
                        }
                    }
                }
                if (replyTo != null) {
                    Message reply = Message.obtain(null, command);
                    reply.setData(result);
                    try { replyTo.send(reply); } catch (Exception ignored) { }
                }
            }, command == MSG_BOOTSTRAP_OWNER
                    ? "atan-owner-bootstrap" : "atan-owner-authorized-command").start();
        }
    });

    private Bundle bootstrapFirstOwner(Bundle request) {
        Bundle result = new Bundle();
        result.putBoolean("authorized", false);
        HttpURLConnection connection = null;
        try {
            String username = request.getString("username", "").trim().toLowerCase(java.util.Locale.ROOT);
            String displayName = request.getString("display_name", "").trim();
            String password = request.getString("password", "");
            if (username.isEmpty() || username.length() > 32
                    || password.length() < 12 || password.length() > 256
                    || displayName.length() > 80) {
                result.putString("result", "أدخل اسم مستخدم صالحاً وكلمة مرور من 12 إلى 256 محرفاً.");
                return result;
            }

            startAccountApi();
            awaitAccountApiReady();
            String bootstrapKey = getOrCreateApiSecret();
            org.json.JSONObject payload = new org.json.JSONObject()
                    .put("bootstrap_key", bootstrapKey)
                    .put("username", username)
                    .put("display_name", displayName.isEmpty() ? "مالك ATAN" : displayName)
                    .put("password", password);
            byte[] body = payload.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);

            connection = (HttpURLConnection) new java.net.URL(
                    "http://127.0.0.1:" + API_PORT + "/api/v1/bootstrap-owner").openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(7000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setFixedLengthStreamingMode(body.length);
            try (java.io.OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }

            int code = connection.getResponseCode();
            java.io.InputStream stream = code >= 200 && code < 400
                    ? connection.getInputStream() : connection.getErrorStream();
            org.json.JSONObject response;
            try (java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                if (stream != null) {
                    byte[] buffer = new byte[2048];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        if (output.size() + count > 16384) {
                            throw new java.io.IOException("استجابة إعداد المالك أكبر من الحد المسموح.");
                        }
                        output.write(buffer, 0, count);
                    }
                }
                response = new org.json.JSONObject(output.toString("UTF-8"));
            }
            if (code != 201) {
                result.putString("result", response.optString("message",
                        response.optString("error", "تعذر إنشاء حساب المالك (HTTP " + code + ").")));
                return result;
            }

            org.json.JSONObject user = response.optJSONObject("user");
            String token = response.optString("token", "");
            if (user == null || !"owner".equals(user.optString("role")) || token.length() < 24) {
                result.putString("result", "استجابة إنشاء المالك لا تحتوي جلسة مالك موثقة.");
                return result;
            }
            result.putBoolean("authorized", true);
            result.putString("owner_token", token);
            result.putString("owner_username", user.optString("username", username));
            result.putString("owner_display_name", user.optString("display_name", displayName));
            result.putString("result", "تم إنشاء حساب المالك الأول والتحقق من دوره لدى ATAN Server.");
            return result;
        } catch (Exception error) {
            result.putString("result", "تعذر إعداد حساب المالك: "
                    + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
            return result;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Every Binder management request must carry a currently valid owner API token. */
    private SSLContext pinnedAtanSslContext() throws Exception {
        Uri uri = Uri.parse("content://org.atanos.controlcenter.tls/certificate");
        final X509Certificate expected;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                throw new SecurityException("ATAN TLS certificate provider unavailable");
            }
            int index = cursor.getColumnIndex("certificate_der_base64");
            if (index < 0) throw new SecurityException("ATAN TLS certificate missing");
            byte[] der = Base64.decode(cursor.getString(index), Base64.DEFAULT);
            expected = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new java.io.ByteArrayInputStream(der));
        }
        expected.checkValidity();
        X509TrustManager trust = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws java.security.cert.CertificateException {
                throw new java.security.cert.CertificateException("Client certificates are not used");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws java.security.cert.CertificateException {
                if (chain == null || chain.length == 0) {
                    throw new java.security.cert.CertificateException("Missing ATAN TLS certificate");
                }
                try {
                    chain[0].checkValidity();
                    if (!MessageDigest.isEqual(expected.getEncoded(), chain[0].getEncoded())) {
                        throw new java.security.cert.CertificateException("ATAN TLS certificate pin mismatch");
                    }
                } catch (java.security.cert.CertificateException error) {
                    throw error;
                } catch (Exception error) {
                    throw new java.security.cert.CertificateException("ATAN TLS verification failed", error);
                }
            }
            @Override public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[]{expected};
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{trust}, new SecureRandom());
        return ssl;
    }

    private boolean verifyOwnerToken(String token) {
        if (token == null || token.length() < 24) return false;
        HttpsURLConnection connection = null;
        try {
            java.net.URL url = new java.net.URL("https://127.0.0.1:18765/api/v1/me");
            connection = (HttpsURLConnection) url.openConnection();
            connection.setSSLSocketFactory(pinnedAtanSslContext().getSocketFactory());
            connection.setHostnameVerifier((host, session) -> "127.0.0.1".equals(host));
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            int code = connection.getResponseCode();
            if (code != 200) return false;
            try (java.io.InputStream input = connection.getInputStream();
                 java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                org.json.JSONObject response = new org.json.JSONObject(output.toString("UTF-8"));
                org.json.JSONObject user = response.optJSONObject("user");
                return user != null && "owner".equals(user.optString("role"));
            }
        } catch (Exception error) {
            android.util.Log.w("ATAN_SERVICE", "Owner token validation failed", error);
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private AtanKernelRuntime runtime;
    private volatile boolean apiStarted;
    private volatile boolean apiStartRequested;
    private volatile boolean shuttingDown;

    public static void start(Context context) {
        Intent intent = new Intent(context, AtanService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void startKernel(Context context, String ownerToken) {
        Intent intent = new Intent(context, AtanService.class)
                .setAction(ACTION_START_KERNEL).putExtra(EXTRA_OWNER_TOKEN, ownerToken);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void stopKernel(Context context, String ownerToken) {
        Intent intent = new Intent(context, AtanService.class)
                .setAction(ACTION_STOP_KERNEL).putExtra(EXTRA_OWNER_TOKEN, ownerToken);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static void stop(Context context, String ownerToken) {
        Intent intent = new Intent(context, AtanService.class)
                .setAction(ACTION_STOP).putExtra(EXTRA_OWNER_TOKEN, ownerToken);
        context.startService(intent);
    }

    /** Compatibility overloads carry no credentials and are rejected by the service. */
    @Deprecated public static void startKernel(Context context) { startKernel(context, null); }
    @Deprecated public static void stopKernel(Context context) { stopKernel(context, null); }
    @Deprecated public static void stop(Context context) { stop(context, null); }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        Notification notification = buildNotification("تهيئة خدمة ATAN OS…");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        getSharedPreferences("atan_runtime", MODE_PRIVATE).edit()
            .putBoolean("service_running", true)
            .putString("service_state", "بدأت خدمة ATAN OS الخلفية")
            .putString("api_state", "جارٍ تشغيل خادم الحسابات")
            .apply();
        runtime = new AtanKernelRuntime();
        reportManagedServiceState("ATS-001", "خدمة ATAN OS الخلفية بدأت", true);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action) || ACTION_START_KERNEL.equals(action)
                || ACTION_STOP_KERNEL.equals(action)) {
            String token = intent == null ? null : intent.getStringExtra(EXTRA_OWNER_TOKEN);
            startAccountApi();
            new Thread(() -> {
                try {
                    awaitAccountApiReady();
                    if (!verifyOwnerToken(token)) {
                        saveKernelState("رُفض أمر التحكم: جلسة المالك غير صالحة.");
                        updateNotification("رُفض أمر تحكم غير موثق");
                        return;
                    }
                    if (ACTION_STOP.equals(action)) {
                        shuttingDown = true;
                        stopRuntime();
                        stopAccountApi();
                        getSharedPreferences("atan_runtime", MODE_PRIVATE).edit()
                            .putBoolean("service_running", false)
                            .putString("service_state", "أوقف المالك خدمة ATAN")
                            .putString("api_state", "متوقف")
                            .putString("kernel_state", "متوقف")
                            .apply();
                        stopForeground(true);
                        stopSelfResult(startId);
                    } else if (ACTION_STOP_KERNEL.equals(action)) {
                        stopKernelRuntime();
                    } else {
                        startKernelRuntime();
                    }
                } catch (Exception error) {
                    String message = error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage();
                    saveKernelState("تعذر تنفيذ أمر المالك: " + message);
                    updateNotification("تعذر تنفيذ أمر المالك");
                }
            }, "atan-owner-service-command").start();
            return ACTION_STOP.equals(action) ? START_NOT_STICKY : START_STICKY;
        }
        startAccountApi();
        return START_STICKY;
    }

    private void stopKernelRuntime() {
        if (runtime != null) runtime.stop();
        saveKernelState("تم إيقاف النواة بطلب إداري موثّق");
        reportManagedServiceState("ATS-003", "نواة ATAN / QEMU متوقفة", false);
        updateNotification("نواة ATAN متوقفة");
    }

    private void startKernelRuntime() {
        if (runtime == null || runtime.isRunning()) return;
        runtime.start(this, new AtanKernelRuntime.Listener() {
            @Override public void onState(String state) {
                saveKernelState(state);
                reportManagedServiceState("ATS-003", state, runtime != null && runtime.isRunning());
                updateNotification(state);
            }
            @Override public void onOutput(String line) {
                android.content.SharedPreferences prefs = getSharedPreferences("atan_runtime", MODE_PRIVATE);
                String old = prefs.getString("kernel_log", "");
                String next = old + line + "\n";
                if (next.length() > 10000) next = next.substring(next.length() - 10000);
                prefs.edit().putString("kernel_log", next).apply();
            }
            @Override public void onExit(int code) {
                saveKernelState("انتهت عملية QEMU برمز خروج: " + code);
                reportManagedServiceState("ATS-003", "انتهت عملية QEMU برمز خروج: " + code, false);
                updateNotification("توقفت النواة (رمز " + code + ")");
            }
        });
    }

    private void startAccountApi() {
        synchronized (this) {
            if (apiStarted || apiStartRequested || shuttingDown) return;
            apiStartRequested = true;
        }
        new Thread(() -> {
            String failure = null;
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(getApplicationContext()));
                }
                String secret = getOrCreateApiSecret();
                Python.getInstance().getModule("atan_server").callAttr(
                    "start_embedded",
                    getFilesDir().getAbsolutePath(),
                    secret,
                    "127.0.0.1",
                    API_PORT
                );
                awaitAccountApiReady();
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            }

            boolean stopImmediately;
            synchronized (this) {
                apiStartRequested = false;
                stopImmediately = shuttingDown;
                apiStarted = failure == null && !stopImmediately;
            }

            if (stopImmediately) {
                stopEmbeddedPythonApi();
            } else if (failure != null) {
                String message = "تعذر تشغيل خادم حسابات ATAN: " + failure;
                saveApiState(message);
                updateNotification(message);
            } else {
                String message = "خادم حسابات ATAN يعمل محلياً على 127.0.0.1:" + API_PORT;
                saveApiState(message);
                updateNotification(message);
            }
        }, "atan-account-api-start").start();
    }

    /** Wait until the embedded API answers a real health request before reporting ready. */
    private void awaitAccountApiReady() throws Exception {
        Exception lastError = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new java.net.URL(
                        "http://127.0.0.1:" + API_PORT + "/api/status").openConnection();
                connection.setConnectTimeout(750);
                connection.setReadTimeout(1000);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "application/json");
                int code = connection.getResponseCode();
                if (code == 200) {
                    try (java.io.InputStream input = connection.getInputStream();
                         java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                        byte[] buffer = new byte[1024];
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            if (output.size() + count > 8192) {
                                throw new java.io.IOException("استجابة فحص خدمة ATAN كبيرة جداً.");
                            }
                            output.write(buffer, 0, count);
                        }
                        org.json.JSONObject body = new org.json.JSONObject(output.toString("UTF-8"));
                        String state = body.optString("status");
                        if ("ATAN OS".equals(body.optString("system"))
                                && "api".equals(body.optString("service"))
                                && ("running".equals(state) || "maintenance".equals(state))) {
                            return;
                        }
                        throw new java.io.IOException("استجابة خادم ATAN غير متطابقة.");
                    }
                }
                lastError = new java.io.IOException("فحص خادم ATAN أعاد HTTP " + code);
            } catch (Exception error) {
                lastError = error;
            } finally {
                if (connection != null) connection.disconnect();
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("أُلغي انتظار جاهزية خادم ATAN.", interrupted);
            }
        }
        throw new java.io.IOException("بدأت خدمة ATAN لكن خادم الحسابات لم يصبح جاهزاً خلال المهلة.", lastError);
    }

    private static final String API_SECRET_KEY_ALIAS = "atan_api_token_secret_v1";

    private SecretKey getOrCreateApiSecretKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(API_SECRET_KEY_ALIAS)) {
            try {
                KeyStore.Entry entry = store.getEntry(API_SECRET_KEY_ALIAS, null);
                if (entry instanceof KeyStore.SecretKeyEntry) {
                    return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                }
            } catch (Exception invalidEntry) {
                android.util.Log.w("ATAN_SECURITY", "Recreating invalid API secret key", invalidEntry);
            }
            store.deleteEntry(API_SECRET_KEY_ALIAS);
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(API_SECRET_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private String encryptApiSecret(String secret,
                                    android.content.SharedPreferences prefs) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateApiSecretKey());
        byte[] encrypted = cipher.doFinal(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        boolean saved = prefs.edit()
                .putString("api_token_secret_iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("api_token_secret_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .remove("api_token_secret")
                .commit();
        if (!saved) throw new IllegalStateException("تعذر حفظ مفتاح أمان خادم الحسابات المشفر.");
        return secret;
    }

    private String getOrCreateApiSecret() throws Exception {
        android.content.SharedPreferences prefs =
            getSharedPreferences("atan_runtime_security", MODE_PRIVATE);
        String encrypted = prefs.getString("api_token_secret_ciphertext", null);
        String iv = prefs.getString("api_token_secret_iv", null);
        if (encrypted != null && iv != null) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateApiSecretKey(),
                        new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
                byte[] clear = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP));
                String restored = new String(clear, java.nio.charset.StandardCharsets.UTF_8);
                if (restored.length() < 40) throw new IllegalStateException("Invalid API secret length");
                return restored;
            } catch (Exception invalidatedKey) {
                // A lost Keystore key invalidates old bearer tokens; regenerate safely.
                prefs.edit().remove("api_token_secret_ciphertext")
                        .remove("api_token_secret_iv").commit();
            }
        }

        String legacy = prefs.getString("api_token_secret", null);
        if (legacy != null && legacy.length() >= 40) {
            return encryptApiSecret(legacy, prefs);
        }

        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String generated = Base64.encodeToString(
            bytes, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING
        );
        return encryptApiSecret(generated, prefs);
    }

    private void stopAccountApi() {
        if (!apiStarted) return;
        apiStarted = false;
        new Thread(this::stopEmbeddedPythonApi, "atan-account-api-stop").start();
    }

    private void stopEmbeddedPythonApi() {
        try {
            if (Python.isStarted()) {
                Python.getInstance().getModule("atan_server").callAttr("stop_embedded");
            }
        } catch (Exception error) {
            android.util.Log.e("ATAN", "تعذر إيقاف خادم الحسابات", error);
        }
    }

    private void reportManagedServiceState(String serviceId, String details, boolean online) {
        try {
            if (Python.isStarted()) {
                Python.getInstance().getModule("atan_server").callAttr(
                        "report_service_state", serviceId, details, online);
            }
        } catch (Exception error) {
            android.util.Log.w("ATAN_SERVICE", "تعذر تحديث حالة الخدمة " + serviceId, error);
        }
    }

    private void saveApiState(String state) {
        getSharedPreferences("atan_runtime", MODE_PRIVATE).edit()
            .putBoolean("service_running", true)
            .putString("api_state", state).apply();
    }

    private void saveKernelState(String state) {
        getSharedPreferences("atan_runtime", MODE_PRIVATE).edit()
            .putString("kernel_state", state).apply();
    }

    private Notification buildNotification(String message) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        return new NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ATAN OS")
            .setContentText(message)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build();
    }

    private void updateNotification(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification(message));
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "خدمة ATAN OS",
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("إشعار دائم أثناء تشغيل خدمات ATAN OS في الخلفية");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private void stopRuntime() {
        if (runtime != null) runtime.stop();
        reportManagedServiceState("ATS-003", "نواة ATAN / QEMU متوقفة", false);
    }

    @Override public void onDestroy() {
        shuttingDown = true;
        stopRuntime();
        stopAccountApi();
        getSharedPreferences("atan_runtime", MODE_PRIVATE).edit()
            .putBoolean("service_running", false)
            .putString("service_state", "خدمة ATAN OS متوقفة")
            .putString("api_state", "متوقف")
            .apply();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return managementMessenger.getBinder(); }
}

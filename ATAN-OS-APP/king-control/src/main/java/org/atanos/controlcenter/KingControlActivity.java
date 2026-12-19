package org.atanos.controlcenter;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Messenger;
import android.os.Handler;
import android.os.Looper;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.Process;
import android.os.StatFs;
import android.os.Message;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.content.ServiceConnection;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import javax.net.ssl.HttpsURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Standalone owner console. Every displayed server value is fetched from the ATAN API;
 * owner commands are routed through the signature-protected Binder bridge, which
 * independently validates the live owner API token before executing management actions.
 */
public final class KingControlActivity extends Activity {
    private static final String DEFAULT_API = "https://127.0.0.1:18765";
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private EditText apiInput, usernameInput, passwordInput;
    private TextView status, details;
    private LinearLayout root, dashboardContent;
    private TextView serverDetails;
    private TextView serverAdminStatus;
    private TextView digitalStatus, digitalClients, digitalNetwork, digitalRx, digitalTx;
    private TextView digitalPort, digitalAddresses, digitalTls, digitalFingerprint;
    private TextView digitalDatabase, digitalStorage, digitalDiscovery, digitalScope, digitalMonitoring;
    private TextView hostCountersView;
    private String dashboardBase;
    private final Handler screenHandler = new Handler(Looper.getMainLooper());
    private boolean serverScreenVisible;
    private boolean serverMetricsLoading;
    private final Runnable serverMetricsTick = new Runnable() {
        @Override public void run() {
            if (!serverScreenVisible || isFinishing()) return;
            refreshServerMetrics();
            screenHandler.postDelayed(this, 2000L);
        }
    };
    private JSONObject dashboardOwner;
    private static final int MSG_GET_STATUS = 1;
    private static final int MSG_START_KERNEL = 2;
    private static final int MSG_STOP_KERNEL = 3;
    private static final int MSG_BOOTSTRAP_OWNER = 4;
    private String token;
    private Messenger serviceMessenger;
    private boolean bound;
    private boolean ownerBootstrapPending;
    private EditText bootstrapUsernameInput, bootstrapDisplayInput, bootstrapPasswordInput;
    private final Messenger replyMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            Bundle b = msg.getData();
            if (msg.what == MSG_BOOTSTRAP_OWNER) {
                ownerBootstrapPending = false;
                if (!b.getBoolean("authorized", false)) {
                    String failure = b.getString("result", "رفضت خدمة ATAN تهيئة حساب المالك.");
                    setStatus(failure);
                    if ("owner_already_exists".equals(failure)) awaitSystemApiReady();
                    return;
                }
                String newToken = b.getString("owner_token", "");
                String newUsername = b.getString("owner_username", "");
                if (newToken.length() < 24 || newUsername.isEmpty()) {
                    setStatus("استجابة تهيئة المالك لا تحتوي جلسة كاملة.");
                    return;
                }
                io.execute(() -> {
                    try {
                        JSONObject me = request(DEFAULT_API, "GET", "/api/v1/me", newToken, null);
                        JSONObject owner = me.getJSONObject("user");
                        if (!"owner".equals(owner.optString("role"))) {
                            throw new SecurityException("الخادم لم يؤكد دور المالك.");
                        }
                        TokenStore.save(KingControlActivity.this, newToken);
                        token = newToken;
                        runOnUiThread(() -> {
                            if (bootstrapPasswordInput != null) bootstrapPasswordInput.setText("");
                            setStatus("تم إنشاء حساب المالك واستعادة جلسته الموثقة.");
                            showDashboard(owner, DEFAULT_API);
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> setStatus("تعذر حفظ جلسة المالك بعد التهيئة: " + safeMessage(error)));
                    }
                });
                return;
            }
            if (!b.getBoolean("authorized", true)) {
                setStatus(b.getString("result", "رفضت خدمة ATAN الأمر."));
                return;
            }
            if (details != null && msg.what == MSG_GET_STATUS) {
                String report = "خدمة ATAN: " + b.getString("service_state", "غير معروف") + "\n"
                    + "خادم الحسابات: " + b.getString("api_state", "غير معروف") + "\n"
                    + "النواة/QEMU: " + b.getString("kernel_state", "غير معروف") + "\n\n"
                    + "سجل النواة:\n" + b.getString("kernel_log", "لا يوجد سجل");
                details.setText(report);
                setStatus("تم جلب الحالة المباشرة من خدمة ATAN عبر Binder");
            } else if (details != null) setStatus(b.getString("result", "تم إرسال الأمر"));
        }
    });
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            serviceMessenger = new Messenger(binder);
            if (token != null && token.length() >= 24) sendRuntimeCommand(MSG_GET_STATUS);
            else setStatus("قناة خدمة ATAN المحمية جاهزة لإعداد حساب المالك الأول.");
        }
        @Override public void onServiceDisconnected(ComponentName name) { serviceMessenger = null; }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        buildLoginScreen();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 18765);
        }
        token = TokenStore.load(this);
        startPrimaryAtanService();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            startEmbeddedServer();
            connectManagementService();
            awaitSystemApiReady();
        }, 1200);
    }

    private void awaitSystemApiReady() {
        io.execute(() -> {
            Exception last = null;
            for (int attempt = 0; attempt < 15; attempt++) {
                try {
                    JSONObject setup = request(DEFAULT_API, "GET", "/api/v1/setup-status", null, null);
                    if (token == null) {
                        String sharedToken = loadPrimaryOwnerSession();
                        if (sharedToken != null) {
                            TokenStore.save(KingControlActivity.this, sharedToken);
                            token = sharedToken;
                        }
                    }
                    final boolean ownerExists = setup.optBoolean("owner_exists", false);
                    runOnUiThread(() -> {
                        if (isFinishing()) return;
                        if (token != null) restoreSession();
                        else if (!ownerExists) buildOwnerBootstrapScreen();
                        else {
                            buildLoginScreen();
                            refreshPublicStatus();
                        }
                    });
                    return;
                } catch (Exception error) {
                    last = error;
                    try { Thread.sleep(800); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
            final String reason = last == null ? "خدمة API لم تستجب" : safeMessage(last);
            runOnUiThread(() -> {
                setStatus("الخادم المركزي بدأ، لكن API النظام لم تصبح جاهزة بعد: " + reason);
                details.setText("تأكد من تثبيت وتشغيل ATAN OS Android App. يمكنك الضغط على فحص اتصال النظام لإعادة المحاولة.");
            });
        });
    }

    /** Start the system API first, then the TLS gateway, before showing owner login. */
    private void startPrimaryAtanService() {
        try {
            // Prefer the production ATAN OS package when both release and test builds are installed.
            String targetPackage = getPackageManager().getLaunchIntentForPackage("org.atanos.system") != null
                    ? "org.atanos.system" : "org.atanos.system.test";
            Intent start = new Intent();
            start.setClassName(targetPackage, "org.atanos.mobile.AtanService");
            start.setAction("org.atanos.mobile.action.START_ATAN");
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(start); else startService(start);
            setStatus("جارٍ تشغيل خدمة النظام ثم بوابة HTTPS المركزية…");
        } catch (Exception e) {
            setStatus("تعذر تشغيل خدمة ATAN OS: " + safeMessage(e));
        }
    }

    private void buildLoginScreen() {
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(30), dp(22), dp(30));
        root.setBackgroundColor(Color.rgb(22, 14, 38));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);

        TextView brand = text("ATAN KING CONTROL CENTER", 22, Color.rgb(177, 135, 255), true);
        brand.setGravity(Gravity.CENTER);
        root.addView(brand, params(-1, -2, 0, 0, 0, 18));
        TextView subtitle = text("مركز القيادة المستقل للملك", 20, Color.WHITE, true);
        subtitle.setGravity(Gravity.CENTER);
        root.addView(subtitle, params(-1, -2, 0, 0, 0, 24));

        status = text("جارٍ فحص اتصال ATAN OS…", 15, Color.rgb(160, 220, 207), false);
        root.addView(status, params(-1, -2, 0, 0, 0, 16));

        // ATAN Server starts as a service; its status is visible in the server panel
        // after the single owner login. No unauthenticated start/stop controls here.
        apiInput = field("عنوان خادم ATAN المحلي", DEFAULT_API);
        usernameInput = field("اسم حساب الملك", "");
        passwordInput = field("كلمة مرور الملك", "");
        passwordInput.setInputType(129);
        addLabel("عنوان API");
        root.addView(apiInput, params(-1, -2, 0, 0, 0, 12));
        addLabel("حساب الملك");
        root.addView(usernameInput, params(-1, -2, 0, 0, 0, 12));
        addLabel("كلمة المرور");
        root.addView(passwordInput, params(-1, -2, 0, 0, 0, 16));

        Button login = button("دخول مركز القيادة");
        login.setOnClickListener(v -> loginOwner());
        root.addView(login, params(-1, dp(54), 0, 0, 0, 12));

        Button check = button("فحص اتصال النظام");
        check.setOnClickListener(v -> refreshPublicStatus());
        root.addView(check, params(-1, dp(54), 0, 0, 0, 16));

        details = text("يبدأ مركز الملك خدمة ATAN OS وبوابة HTTPS تلقائياً. يلزم تثبيت تطبيقي ATAN OS وATAN King Control Center معاً.", 14, Color.LTGRAY, false);
        root.addView(details, params(-1, -2, 0, 0, 0, 8));
        setContentView(scroll);
    }

    /** Restore the already authenticated owner session from ATAN OS.
     * The provider is protected by an Android signature permission; the API
     * below still validates the token and confirms the owner role.
     */
    private String loadPrimaryOwnerSession() {
        try (Cursor cursor = getContentResolver().query(
                Uri.parse("content://org.atanos.system.session/owner"),
                new String[]{"owner_token"}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex("owner_token");
                if (index >= 0) {
                    String shared = cursor.getString(index);
                    if (shared != null && shared.length() >= 24) return shared;
                }
            }
        } catch (Exception error) {
            android.util.Log.i("ATAN_KING", "Primary owner session not available", error);
        }
        return null;
    }

    /** First-owner creation stays inside King Control. The API bootstrap key never leaves ATAN Service. */
    private void buildOwnerBootstrapScreen() {
        stopServerMetricsPolling();
        root.removeAllViews();
        root.setPadding(dp(22), dp(30), dp(22), dp(30));
        root.setBackgroundColor(Color.rgb(22, 14, 38));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView brand = text("ATAN KING CONTROL 🤴", 23, Color.rgb(177, 135, 255), true);
        brand.setGravity(Gravity.CENTER);
        root.addView(brand, params(-1, -2, 0, 0, 0, 18));
        root.addView(text("إعداد حساب المالك الأول", 22, Color.WHITE, true),
                params(-1, -2, 0, 0, 0, 8));
        root.addView(text("لا يوجد مالك في قاعدة بيانات ATAN بعد. أنشئ حساب المالك هنا مرة واحدة. مفتاح تهيئة الخادم يبقى داخل ATAN Service ولا يُرسل إلى الشبكة.",
                14, Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 16));

        bootstrapUsernameInput = field("اسم حساب المالك (حتى 32 محرفاً)", "");
        bootstrapDisplayInput = field("اسم العرض (اختياري)", "");
        bootstrapPasswordInput = field("كلمة مرور قوية — 12 محرفاً على الأقل", "");
        bootstrapPasswordInput.setInputType(129);

        Button create = button("إنشاء حساب المالك الأول");
        create.setOnClickListener(v -> bootstrapFirstOwner());
        root.addView(create, params(-1, dp(54), 0, 18, 0, 10));

        Button retryConnection = button("إعادة الاتصال بخدمة ATAN");
        retryConnection.setOnClickListener(v -> connectManagementService());
        root.addView(retryConnection, params(-1, dp(50), 0, 0, 0, 8));
        Button recheckSetup = button("إعادة فحص وجود حساب المالك");
        recheckSetup.setOnClickListener(v -> awaitSystemApiReady());
        root.addView(recheckSetup, params(-1, dp(50), 0, 0, 0, 8));

        details = text("سيتم إنشاء حساب واحد فقط بدور owner، ثم يتحقق King Control من الجلسة عبر HTTPS ويحفظها محلياً بشكل مشفر.",
                13, Color.LTGRAY, false);
        root.addView(details, params(-1, -2, 0, 10, 0, 0));
        status = details;
    }

    private void bootstrapFirstOwner() {
        if (ownerBootstrapPending) {
            setStatus("طلب إعداد المالك قيد التنفيذ بالفعل.");
            return;
        }
        String username = bootstrapUsernameInput == null ? "" :
                bootstrapUsernameInput.getText().toString().trim();
        String displayName = bootstrapDisplayInput == null ? "" :
                bootstrapDisplayInput.getText().toString().trim();
        String password = bootstrapPasswordInput == null ? "" :
                bootstrapPasswordInput.getText().toString();
        if (username.isEmpty() || username.length() > 32
                || password.length() < 12 || password.length() > 256
                || displayName.length() > 80) {
            setStatus("اسم الحساب مطلوب (حتى 32 محرفاً)، وكلمة المرور بين 12 و256 محرفاً.");
            return;
        }
        if (serviceMessenger == null) {
            connectManagementService();
            setStatus("قناة خدمة ATAN غير جاهزة بعد. أعد المحاولة بعد ظهور اتصال الخدمة.");
            return;
        }
        try {
            Message message = Message.obtain(null, MSG_BOOTSTRAP_OWNER);
            Bundle data = new Bundle();
            data.putString("username", username);
            data.putString("display_name", displayName);
            data.putString("password", password);
            message.setData(data);
            message.replyTo = replyMessenger;
            ownerBootstrapPending = true;
            serviceMessenger.send(message);
            bootstrapPasswordInput.setText("");
            setStatus("جارٍ إنشاء حساب المالك عبر قناة Binder المحمية والتحقق منه لدى الخادم...");
        } catch (Exception error) {
            ownerBootstrapPending = false;
            setStatus("تعذر إرسال طلب إعداد المالك: " + safeMessage(error));
        }
    }

    private void refreshPublicStatus() {
        final String base = apiBase();
        setStatus("جارٍ الاتصال بخادم ATAN…");
        io.execute(() -> {
            try {
                JSONObject health = request(base, "GET", "/api/status", null, null);
                JSONObject setup = request(base, "GET", "/api/v1/setup-status", null, null);
                runOnUiThread(() -> {
                    status.setText("الخادم المحلي: " + health.optString("status", "غير معروف"));
                    String apiReport = "النظام: " + health.optString("system", "ATAN OS")
                            + "\nقاعدة البيانات: " + health.optString("database", "غير معروفة")
                            + "\nحساب الملك موجود: " + (setup.optBoolean("owner_exists") ? "نعم" : "لا")
                            + "\nعدد الحسابات: " + setup.optInt("user_count")
                            + "\n\nملاحظة: هذا الفحص يثبت استجابة API فقط، ولا يثبت تشغيل النواة أو QEMU.";
                    if (serverDetails != null) serverDetails.setText(apiReport);
                    else if (details != null) details.setText(apiReport);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("الخادم غير متاح");
                    details.setText("تعذر الاتصال: " + safeMessage(e)
                            + "\n\nافتح ATAN OS Android App أولاً لتشغيل خادم الحسابات المحلي، ثم أعد الفحص.");
                });
            }
        });
    }

    private void restoreSession() {
        final String base = apiBase();
        setStatus("جارٍ التحقق من جلسة الملك لدى الخادم…");
        io.execute(() -> {
            try {
                JSONObject me = request(base, "GET", "/api/v1/me", token, null);
                JSONObject user = me.getJSONObject("user");
                if (!"owner".equals(user.optString("role"))) throw new SecurityException("الحساب ليس مالكاً");
                runOnUiThread(() -> showDashboard(user, base));
            } catch (Exception e) {
                // Keep the encrypted owner token on transient gateway/service failures.
                // A failed network check is not proof that the owner session is revoked.
                final String reason = safeMessage(e);
                runOnUiThread(() -> {
                    setStatus("تعذر التحقق من جلسة الملك حالياً؛ بقيت الجلسة المحفوظة كما هي.");
                    details.setText("سبب التعذر: " + reason
                            + "\nأعد المحاولة بعد التأكد من تشغيل ATAN OS وATAN Server، أو سجّل الدخول مجدداً إذا انتهت الجلسة فعلاً.");
                    Button retry = button("إعادة محاولة استعادة جلسة الملك");
                    retry.setOnClickListener(v -> restoreSession());
                    root.addView(retry, params(-1, dp(52), 0, 8, 0, 8));
                    Button signIn = button("العودة إلى تسجيل الدخول");
                    signIn.setOnClickListener(v -> buildLoginScreen());
                    root.addView(signIn, params(-1, dp(52), 0, 0, 0, 8));
                });
            }
        });
    }

    private void loginOwner() {
        final String base = apiBase();
        final String username = usernameInput.getText().toString().trim();
        final String password = passwordInput.getText().toString();
        if (username.isEmpty() || password.isEmpty()) {
            setStatus("أدخل اسم حساب الملك وكلمة المرور");
            return;
        }
        setStatus("جارٍ التحقق من حساب الملك…");
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("username", username).put("password", password);
                JSONObject result = request(base, "POST", "/api/v1/login", null, body);
                JSONObject user = result.getJSONObject("user");
                if (!"owner".equals(user.optString("role"))) {
                    throw new SecurityException("هذا الحساب ليس حساب الملك");
                }
                String newToken = result.getString("token");
                TokenStore.save(this, newToken);
                token = newToken;
                runOnUiThread(() -> {
                    passwordInput.setText("");
                    showDashboard(user, base);
                });
            } catch (Exception e) {
                runOnUiThread(() -> setStatus("فشل دخول الملك: " + safeMessage(e)));
            }
        });
    }

    /**
     * The owner console opens on a chooser, not on a mixed dashboard.
     * Each choice replaces the entire content with its own full-screen workspace.
     */
    private void showDashboard(JSONObject owner, String base) {
        dashboardBase = base;
        dashboardOwner = owner;
        showWorkspaceChooser();
    }

    private void showWorkspaceChooser() {
        stopServerMetricsPolling();
        details = null;
        serverDetails = null;
        dashboardContent = null;
        root.removeAllViews();
        root.setPadding(dp(18), dp(24), dp(18), dp(24));
        root.setBackgroundColor(Color.rgb(18, 13, 31));
        root.addView(text("ATAN KING CONTROL 🤴", 24, Color.rgb(177, 135, 255), true),
                params(-1, -2, 0, 0, 0, 8));
        root.addView(text("اختر مساحة العمل — كل شاشة مستقلة وتفتح بملء الصفحة",
                15, Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 22));
        root.addView(text("مرحباً " + (dashboardOwner == null ? "الملك"
                : dashboardOwner.optString("display_name", dashboardOwner.optString("username")))
                + " — جلسة ملك واحدة موثقة", 14, Color.rgb(93, 226, 195), true),
                params(-1, -2, 0, 0, 0, 24));

        LinearLayout choices = new LinearLayout(this);
        choices.setOrientation(LinearLayout.HORIZONTAL);
        choices.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        choices.setWeightSum(2f);

        LinearLayout kingCard = new LinearLayout(this);
        kingCard.setOrientation(LinearLayout.VERTICAL);
        kingCard.setGravity(Gravity.CENTER);
        kingCard.setPadding(dp(12), dp(24), dp(12), dp(24));
        kingCard.setBackgroundColor(Color.rgb(48, 29, 68));
        kingCard.addView(text("تحكم الملك", 23, Color.rgb(205, 170, 255), true),
                params(-1, -2, 0, 0, 0, 12));
        kingCard.addView(text("إدارة النظام والنواة والخدمات والحسابات والحماية والعدادات العامة.",
                14, Color.WHITE, false), params(-1, -2, 0, 0, 0, 12));
        Button openKing = button("فتح شاشة تحكم الملك");
        kingCard.addView(openKing, params(-1, dp(54), 0, 8, 0, 0));

        LinearLayout serverCard = new LinearLayout(this);
        serverCard.setOrientation(LinearLayout.VERTICAL);
        serverCard.setGravity(Gravity.CENTER);
        serverCard.setPadding(dp(12), dp(24), dp(12), dp(24));
        serverCard.setBackgroundColor(Color.rgb(22, 52, 57));
        serverCard.addView(text("04 — ATAN Server", 23, Color.rgb(93, 226, 195), true),
                params(-1, -2, 0, 0, 0, 12));
        serverCard.addView(text("مركز إدارة الخادم والشبكة والأمن والخدمات الرقمية ومراقبة الموارد.",
                14, Color.WHITE, false), params(-1, -2, 0, 0, 0, 12));
        Button openServer = button("فتح القسم رقم 4");
        serverCard.addView(openServer, params(-1, dp(54), 0, 8, 0, 0));

        choices.addView(kingCard, new LinearLayout.LayoutParams(0, -2, 1f));
        choices.addView(serverCard, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(choices, params(-1, -2, 0, 0, 0, 18));
        status = text("اختر إحدى الشاشتين. لن تظهر أدوات السيرفر داخل شاشة تحكم الملك أو العكس.",
                13, Color.LTGRAY, false);
        root.addView(status, params(-1, -2, 0, 10, 0, 10));
        openKing.setOnClickListener(v -> showKingControlScreen());
        openServer.setOnClickListener(v -> showServerScreen());
    }

    private void addWorkspaceBack(String title, int accent, Runnable action) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("↩ رجوع");
        header.addView(back, new LinearLayout.LayoutParams(dp(112), dp(48)));
        TextView heading = text(title, 22, accent, true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1f);
        titleParams.setMargins(dp(8), 0, 0, 0);
        header.addView(heading, titleParams);
        root.addView(header, params(-1, dp(56), 0, 0, 0, 12));
        back.setOnClickListener(v -> action.run());
    }

    private void showKingControlScreen() {
        stopServerMetricsPolling();
        serverDetails = null;
        details = null;
        root.removeAllViews();
        root.setPadding(dp(16), dp(18), dp(16), dp(18));
        root.setBackgroundColor(Color.rgb(28, 18, 42));
        addWorkspaceBack("تحكم الملك", Color.rgb(205, 170, 255), this::showWorkspaceChooser);
        status = text("مساحة إدارة النظام — أوامر الملك الموثقة فقط", 14,
                Color.rgb(93, 226, 195), false);
        root.addView(status, params(-1, -2, 0, 0, 0, 10));

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        Button systemTab = button("النظام والعدادات");
        Button communityTab = button("الحسابات والإدارة");
        tabs.addView(systemTab, new LinearLayout.LayoutParams(0, dp(50), 1f));
        tabs.addView(communityTab, new LinearLayout.LayoutParams(0, dp(50), 1f));
        root.addView(tabs, params(-1, dp(54), 0, 0, 0, 10));

        dashboardContent = new LinearLayout(this);
        dashboardContent.setOrientation(LinearLayout.VERTICAL);
        root.addView(dashboardContent, params(-1, -2, 0, 0, 0, 8));
        systemTab.setOnClickListener(v -> showSystemScreen(dashboardBase));
        communityTab.setOnClickListener(v -> showCommunityScreen(dashboardBase));
        showSystemScreen(dashboardBase);
    }

    private void showServerScreen() {
        stopServerMetricsPolling();
        details = null;
        dashboardContent = null;
        serverDetails = null;
        serverScreenVisible = true;
        serverMetricsLoading = false;
        root.removeAllViews();
        root.setPadding(dp(16), dp(18), dp(16), dp(24));
        root.setBackgroundColor(Color.rgb(9, 18, 31));
        addWorkspaceBack("04 — ATAN Server", Color.rgb(93, 226, 195), this::showWorkspaceChooser);
        root.addView(text("مركز البنية الرقمية — إدارة الخادم والشبكة والأمن والخدمات",
                14, Color.rgb(176, 205, 214), false), params(-1, -2, 0, 0, 0, 14));

        LinearLayout overview = new LinearLayout(this);
        overview.setOrientation(LinearLayout.VERTICAL);
        root.addView(overview, params(-1, -2, 0, 0, 0, 8));

        addDigitalSection(overview, "حالة المنصة");
        LinearLayout rowOne = addDigitalRow(overview);
        digitalStatus = addDigitalMetric(rowOne, "حالة الخادم", "جارٍ الفحص", "خدمة HTTPS المركزية");
        digitalClients = addDigitalMetric(rowOne, "الاتصالات النشطة", "—", "عملاء TLS الحاليون");
        LinearLayout rowTwo = addDigitalRow(overview);
        digitalNetwork = addDigitalMetric(rowTwo, "اتصال الجهاز", "—", "الشبكة النشطة");
        digitalPort = addDigitalMetric(rowTwo, "منفذ الخدمة", String.valueOf(EmbeddedServerService.PORT), "بوابة ATAN الآمنة");

        addDigitalSection(overview, "الشبكة وحركة البيانات");
        LinearLayout trafficRow = addDigitalRow(overview);
        digitalRx = addDigitalMetric(trafficRow, "البيانات المستقبلة", "—", "منذ إقلاع Android");
        digitalTx = addDigitalMetric(trafficRow, "البيانات المرسلة", "—", "منذ إقلاع Android");
        digitalAddresses = addDigitalWideMetric(overview, "عناوين الشبكة المحلية",
                "جارٍ اكتشاف العناوين…", "العناوين التي يعرضها الخادم على واجهات الشبكة المتاحة");

        addDigitalSection(overview, "الأمن والاتصال");
        LinearLayout securityRow = addDigitalRow(overview);
        digitalTls = addDigitalMetric(securityRow, "قناة الحماية", "—", "HTTPS مع TLS");
        digitalDiscovery = addDigitalMetric(securityRow, "اكتشاف الخدمة", "—", "DNS-SD المحلي");
        digitalFingerprint = addDigitalWideMetric(overview, "بصمة شهادة الخادم",
                "جارٍ التحقق…", "تُستخدم لمطابقة هوية بوابة ATAN قبل قبول الاتصال");

        addDigitalSection(overview, "الخدمات والتخزين");
        LinearLayout servicesRow = addDigitalRow(overview);
        digitalDatabase = addDigitalMetric(servicesRow, "محرك قاعدة البيانات", "جارٍ الفحص", "نوع المحرك الذي تستخدمه API النظام");
        digitalStorage = addDigitalMetric(servicesRow, "التخزين المتاح", "جارٍ القراءة", "مساحة وحدة ملفات التطبيق");
        digitalScope = addDigitalWideMetric(overview, "نطاق الخادم",
                "—", "نطاق واجهات الشبكة التي يستمع عليها الخادم");
        digitalMonitoring = addDigitalWideMetric(overview, "تحديث مؤشرات اللوحة",
                "تحديث تلقائي كل ثانيتين", "قراءة دورية أثناء فتح شاشة ATAN Server فقط؛ ليست مراقبة خلفية دائمة");

        addDigitalSection(overview, "التحكم والتشغيل");
        Button startServer = button("تشغيل بوابة HTTPS المحلية");
        startServer.setOnClickListener(v -> startEmbeddedServer());
        overview.addView(startServer, params(-1, dp(50), 0, 0, 0, 8));
        Button stopServer = button("إيقاف بوابة HTTPS المحلية");
        stopServer.setOnClickListener(v -> stopEmbeddedServer());
        overview.addView(stopServer, params(-1, dp(50), 0, 0, 0, 8));
        Button probeServer = button("فحص الاتصال والشهادة الآن");
        probeServer.setOnClickListener(v -> probeEmbeddedServer());
        overview.addView(probeServer, params(-1, dp(50), 0, 0, 0, 8));
        Button refresh = button("تحديث جميع المؤشرات");
        refresh.setOnClickListener(v -> refreshServerMetrics());
        overview.addView(refresh, params(-1, dp(50), 0, 0, 0, 8));

        serverDetails = addDigitalWideMetric(overview, "آخر تقرير تشخيص",
                "جارٍ جمع البيانات الحقيقية من الخادم…",
                "المؤشرات تُقرأ من الخدمة وواجهات Android المتاحة.");

        addDigitalSection(overview, "إدارة ATAN Server");
        serverAdminStatus = addDigitalWideMetric(overview, "حالة لوحة الإدارة",
                "اضغط تحديث لقراءة بيانات الخادم المحمية.",
                "هذه البيانات تأتي من API الخادم بعد التحقق من جلسة المالك.");
        Button refreshAdmin = button("تحديث لوحة إدارة الخادم");
        refreshAdmin.setOnClickListener(v -> loadServerAdminData());
        overview.addView(refreshAdmin, params(-1, dp(48), 0, 0, 0, 7));
        Button maintenance = button("إيقاف دخول المستخدمين — وضع الصيانة");
        maintenance.setOnClickListener(v -> confirmServerMode("maintenance"));
        overview.addView(maintenance, params(-1, dp(48), 0, 0, 0, 7));
        Button activate = button("استئناف تشغيل النظام");
        activate.setOnClickListener(v -> confirmServerMode("active"));
        overview.addView(activate, params(-1, dp(48), 0, 0, 0, 7));
        Button community = button("إدارة الحسابات والطلبات والرسائل");
        community.setOnClickListener(v -> {
            showKingControlScreen();
            showCommunityScreen(dashboardBase);
        });
        overview.addView(community, params(-1, dp(48), 0, 0, 0, 7));
        refreshServerMetrics();
        loadServerAdminData();
        screenHandler.postDelayed(serverMetricsTick, 2000L);
    }

    private void addDigitalSection(LinearLayout parent, String heading) {
        TextView title = text(heading, 17, Color.rgb(93, 226, 195), true);
        parent.addView(title, params(-1, -2, 0, 14, 0, 8));
    }

    private LinearLayout addDigitalRow(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        parent.addView(row, params(-1, -2, 0, 0, 0, 8));
        return row;
    }

    private TextView addDigitalMetric(LinearLayout parent, String heading, String initial, String note) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(14), dp(13), dp(14));
        card.setBackgroundColor(Color.rgb(22, 39, 55));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(0, -2, 1f);
        cardParams.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(card, cardParams);
        card.addView(text(heading, 14, Color.rgb(177, 196, 207), true), params(-1, -2, 0, 0, 0, 7));
        TextView value = text(initial, 20, Color.WHITE, true);
        value.setMinHeight(dp(28));
        card.addView(value, params(-1, -2, 0, 0, 0, 5));
        card.addView(text(note, 12, Color.rgb(143, 166, 181), false), params(-1, -2, 0, 0, 0, 0));
        return value;
    }

    private TextView addDigitalWideMetric(LinearLayout parent, String heading, String initial, String note) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(12), dp(13), dp(12));
        card.setBackgroundColor(Color.rgb(22, 39, 55));
        parent.addView(card, params(-1, -2, 0, 0, 0, 8));
        card.addView(text(heading, 15, Color.rgb(177, 196, 207), true), params(-1, -2, 0, 0, 0, 7));
        TextView value = text(initial, 15, Color.WHITE, false);
        value.setTextIsSelectable(true);
        card.addView(value, params(-1, -2, 0, 0, 0, 6));
        card.addView(text(note, 12, Color.rgb(143, 166, 181), false), params(-1, -2, 0, 0, 0, 0));
        return value;
    }

    private void refreshServerMetrics() {
        if (!serverScreenVisible || serverMetricsLoading) return;
        serverMetricsLoading = true;
        long rx = TrafficStats.getUidRxBytes(Process.myUid());
        long tx = TrafficStats.getUidTxBytes(Process.myUid());
        String rxText = rx == TrafficStats.UNSUPPORTED ? "غير مدعوم" : android.text.format.Formatter.formatShortFileSize(this, rx);
        String txText = tx == TrafficStats.UNSUPPORTED ? "غير مدعوم" : android.text.format.Formatter.formatShortFileSize(this, tx);
        String network = "غير متصل";
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network active = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = active == null || cm == null ? null : cm.getNetworkCapabilities(active);
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) network = "Wi-Fi";
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) network = "بيانات الهاتف";
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) network = "Ethernet";
                else network = "شبكة متصلة";
            }
        } catch (Exception ignored) { }
        String storageText = "غير متاح";
        try {
            StatFs storage = new StatFs(getFilesDir().getAbsolutePath());
            storageText = android.text.format.Formatter.formatShortFileSize(this, storage.getAvailableBytes()) + " متاح";
        } catch (Exception ignored) { }
        final String net = network;
        final String received = rxText;
        final String sent = txText;
        final String availableStorage = storageText;
        io.execute(() -> {
            String state = "تعذر قراءة حالة الخدمة";
            String clients = "غير متاح";
            String port = String.valueOf(EmbeddedServerService.PORT);
            String transport = "غير متاح";
            String addresses = "غير متاحة";
            String fingerprint = "غير متاحة";
            String discovery = "غير متاح";
            String scope = "غير معروف";
            String database = "تعذر قراءة حالة API";
            try {
                JSONObject health = requestEmbeddedHealth();
                state = health.optString("status", "غير معروف");
                clients = String.valueOf(Math.max(0, health.optInt("active_clients", 0) - 1));
                port = String.valueOf(health.optInt("port", EmbeddedServerService.PORT));
                transport = health.optString("transport", "https").toUpperCase(java.util.Locale.ROOT)
                        + " / TLS 1.2+";
                fingerprint = health.optString("tls_fingerprint", "غير متاحة");
                discovery = health.optString("discovery", "_atan-central._tcp.");
                scope = health.optString("scope", "غير معروف");
                JSONArray list = health.optJSONArray("addresses");
                if (list != null && list.length() > 0) {
                    StringBuilder value = new StringBuilder();
                    for (int i = 0; i < list.length(); i++) {
                        if (i > 0) value.append("\n");
                        value.append(list.optString(i));
                    }
                    addresses = value.toString();
                } else {
                    addresses = "لم يُكتشف عنوان شبكة حالياً";
                }
            } catch (Exception ignored) {
                state = "غير مستجيب محلياً";
            }
            try {
                JSONObject api = request(dashboardBase, "GET", "/api/status", null, null);
                database = api.optString("database", "غير معلومة");
            } catch (Exception ignored) {
                database = "API النظام غير متاحة";
            }
            final String serverState = state, activeClients = clients, serverPort = port;
            final String serverTransport = transport, serverAddresses = addresses;
            final String serverFingerprint = fingerprint, serverDiscovery = discovery;
            final String serverScope = scope, databaseState = database;
            runOnUiThread(() -> {
                serverMetricsLoading = false;
                if (!serverScreenVisible || isFinishing()) return;
                if (digitalStatus != null) digitalStatus.setText(serverState);
                if (digitalClients != null) digitalClients.setText(activeClients);
                if (digitalNetwork != null) digitalNetwork.setText(net);
                if (digitalPort != null) digitalPort.setText(serverPort);
                if (digitalRx != null) digitalRx.setText(received);
                if (digitalTx != null) digitalTx.setText(sent);
                if (digitalAddresses != null) digitalAddresses.setText(serverAddresses);
                if (digitalTls != null) digitalTls.setText(serverTransport);
                if (digitalFingerprint != null) digitalFingerprint.setText(serverFingerprint);
                if (digitalDiscovery != null) digitalDiscovery.setText(serverDiscovery);
                if (digitalDatabase != null) digitalDatabase.setText(databaseState);
                if (digitalStorage != null) digitalStorage.setText(availableStorage);
                if (digitalScope != null) digitalScope.setText(serverScope);
                if (digitalMonitoring != null) digitalMonitoring.setText("تحديث الشاشة نشط — كل ثانيتين");
                if (serverDetails != null) {
                    serverDetails.setText("حالة الخادم: " + serverState
                            + "\nحالة الشبكة: " + net
                            + "\nالاتصالات النشطة: " + activeClients
                            + "\nالمنفذ: " + serverPort
                            + "\nقناة الاتصال: " + serverTransport
                            + "\nقاعدة البيانات: " + databaseState
                            + "\nالتخزين المتاح للتطبيق: " + availableStorage
                            + "\nالبيانات المستقبلة: " + received
                            + "\nالبيانات المرسلة: " + sent
                            + "\nاكتشاف الخدمة: " + serverDiscovery
                            + "\nنطاق الاستماع: " + serverScope
                            + "\nالعناوين المحلية:\n" + serverAddresses);
                }
            });
        });
    }

    private void loadServerAdminData() {
        if (serverAdminStatus == null || token == null || dashboardBase == null) {
            if (serverAdminStatus != null) serverAdminStatus.setText("يلزم تسجيل الدخول بجلسة المالك لعرض إدارة الخادم.");
            return;
        }
        serverAdminStatus.setText("جارٍ جلب الإعدادات والخدمات والاتصالات وسجل التدقيق...");
        io.execute(() -> {
            try {
                JSONObject overview = request(dashboardBase, "GET", "/api/v1/admin/overview", token, null);
                JSONObject config = request(dashboardBase, "GET", "/api/v1/admin/config", token, null);
                JSONObject servicesResult = request(dashboardBase, "GET", "/api/v1/admin/services", token, null);
                JSONObject connections = request(dashboardBase, "GET", "/api/v1/admin/connections", token, null);
                JSONObject auditResult = request(dashboardBase, "GET", "/api/v1/admin/audit", token, null);
                JSONArray services = servicesResult.optJSONArray("services");
                JSONArray online = connections.optJSONArray("online_users");
                JSONArray audit = auditResult.optJSONArray("entries");
                JSONObject apiConfig = config.optJSONObject("api");
                JSONObject databaseConfig = config.optJSONObject("database");
                JSONObject securityConfig = config.optJSONObject("security");
                StringBuilder report = new StringBuilder();
                report.append("حالة النظام: ").append("maintenance".equals(overview.optString("mode")) ? "صيانة" : "نشط");
                report.append("\nحالة عملية API: ").append(overview.optString("server_process", "غير معروفة"));
                report.append("\nسبب الصيانة: ").append(overview.optString("maintenance_reason", "—"));
                report.append("\nحسابات المستخدمين: ").append(overview.optInt("user_count"));
                report.append("\nمدة تشغيل API: ").append(overview.optLong("uptime_seconds")).append(" ثانية");
                report.append("\nقاعدة البيانات: ").append(overview.optString("database", "غير معروفة"));
                report.append("\nعدد سجلات التدقيق: ").append(overview.optInt("audit_entries"));
                report.append("\nسجلات الجلسات الملغاة غير المنتهية: ").append(overview.optInt("revoked_tokens"));
                report.append("\n\nإعدادات API الفعلية:");
                report.append("\nالاستماع الداخلي: ").append(apiConfig == null ? "—" : apiConfig.optString("bind_host"));
                report.append("\nمنفذ API الداخلي: ").append(apiConfig == null ? "—" : apiConfig.optInt("port"));
                report.append("\nالنقل الداخلي: HTTP محصور في loopback؛ الوصول الشبكي عبر بوابة HTTPS");
                report.append("\nقاعدة البيانات: ").append(databaseConfig == null ? "—" : databaseConfig.optString("engine"));
                report.append("\nوضع SQLite: ").append(databaseConfig == null ? "—" : databaseConfig.optString("journal_mode"))
                        .append(" — المفاتيح الأجنبية: ").append(databaseConfig != null && databaseConfig.optBoolean("foreign_keys") ? "مفعّلة" : "غير مؤكدة");
                report.append("\nحدود الوصول الشبكي: ").append(config.optString("network_exposure", "غير متاح"));
                report.append("\nتجزئة كلمات المرور: ").append(securityConfig == null ? "—" : securityConfig.optString("password_hash"));
                report.append("\nمدة الجلسة: ").append(securityConfig == null ? 0 : securityConfig.optInt("token_ttl_seconds") / 3600).append(" ساعة");
                report.append("\nحد محاولات الدخول: ").append(securityConfig == null ? 0 : securityConfig.optInt("login_max_attempts"))
                        .append(" خلال ").append(securityConfig == null ? 0 : securityConfig.optInt("login_window_seconds") / 60).append(" دقيقة");
                String rateLimitStorage = securityConfig == null ? "" : securityConfig.optString("login_rate_limit_storage");
                report.append("\nتخزين محدد المحاولات: ").append("sqlite_persistent".equals(rateLimitStorage)
                        ? "SQLite — محفوظ بعد إعادة تشغيل الخادم" : rateLimitStorage);
                report.append("\nأقصى حجم لطلب API: ").append(securityConfig == null ? 0 : securityConfig.optInt("max_request_body_bytes") / 1024).append(" KiB");
                JSONObject monitoringConfig = config.optJSONObject("monitoring");
                report.append("\nمهلة اعتبار الخدمة متصلة: ").append(monitoringConfig == null ? 0 : monitoringConfig.optInt("managed_service_online_seconds")).append(" ثانية");
                report.append("\nنافذة اعتبار المستخدم حاضراً: ").append(monitoringConfig == null ? 0 : monitoringConfig.optInt("user_presence_online_seconds")).append(" ثانية");
                report.append("\n\nالخدمات المُدارة:");
                if (services != null) for (int i = 0; i < services.length(); i++) {
                    JSONObject item = services.optJSONObject(i);
                    if (item == null) continue;
                    String state = item.optString("status", "unknown");
                    report.append("\n• ").append(item.optString("service_id")).append(" — ")
                            .append(item.optString("name")).append(": ")
                            .append("online".equals(state) ? "متصل" : "offline".equals(state) ? "انقطع الاتصال" : "لم يرسل الوكيل إشارة")
                            .append(" — ").append(item.optString("details", ""));
                }
                report.append("\n\nالمستخدمون الحاضرون الآن: ").append(online == null ? 0 : online.length());
                if (online != null) for (int i = 0; i < online.length(); i++) {
                    JSONObject item = online.optJSONObject(i);
                    if (item != null) report.append("\n• ").append(item.optString("display_name", item.optString("username")));
                }
                report.append("\n\nأحدث سجلات التدقيق:");
                if (audit != null) {
                    int limit = Math.min(5, audit.length());
                    for (int i = 0; i < limit; i++) {
                        JSONObject item = audit.optJSONObject(i);
                        if (item != null) report.append("\n• ").append(item.optString("actor", "النظام"))
                                .append(" — ").append(item.optString("action"))
                                .append(" — ").append(item.optLong("created_at"));
                    }
                    if (limit == 0) report.append("\nلا توجد عمليات مسجلة بعد.");
                }
                final String value = report.toString();
                runOnUiThread(() -> {
                    if (serverAdminStatus != null && serverScreenVisible) serverAdminStatus.setText(value);
                    setStatus("تم تحديث بيانات إدارة ATAN Server من الخادم.");
                });
            } catch (Exception error) {
                final String message = "تعذر تحميل لوحة إدارة الخادم: " + safeMessage(error);
                runOnUiThread(() -> {
                    if (serverAdminStatus != null && serverScreenVisible) serverAdminStatus.setText(message);
                    setStatus(message);
                });
            }
        });
    }

    private void confirmServerMode(String mode) {
        final boolean maintenance = "maintenance".equals(mode);
        EditText reason = new EditText(this);
        reason.setSingleLine(false);
        reason.setMinLines(2);
        reason.setHint(maintenance ? "سبب الصيانة (يظهر للمستخدمين)" : "ملاحظة استئناف التشغيل (اختيارية)");
        new AlertDialog.Builder(this)
                .setTitle(maintenance ? "تأكيد وضع الصيانة" : "تأكيد استئناف النظام")
                .setMessage(maintenance
                        ? "سيُمنع المستخدمون من تسجيل الدخول واستخدام API حتى استئناف التشغيل. تبقى الحسابات والبيانات محفوظة."
                        : "سيُعاد السماح للمستخدمين باستخدام النظام.")
                .setView(reason)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("تأكيد", (dialog, which) -> {
                    String note = reason.getText().toString().trim();
                    io.execute(() -> {
                        try {
                            JSONObject body = new JSONObject().put("mode", mode).put("reason", note);
                            request(dashboardBase, "POST", "/api/v1/admin/system-state", token, body);
                            runOnUiThread(() -> {
                                setStatus(maintenance ? "تم تفعيل وضع الصيانة في ATAN Server." : "تم استئناف تشغيل ATAN Server.");
                                loadServerAdminData();
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> setStatus("تعذر تغيير وضع الخادم: " + safeMessage(error)));
                        }
                    });
                }).show();
    }

    private void stopServerMetricsPolling() {
        serverScreenVisible = false;
        screenHandler.removeCallbacks(serverMetricsTick);
    }

    /** Screen 1: preserve the existing runtime, kernel, service and server controls. */
    private void showSystemScreen(String base) {
        dashboardContent.removeAllViews();
        details = text("جارٍ تحميل حالة النظام والحسابات…", 15, Color.LTGRAY, false);
        dashboardContent.addView(details, params(-1, -2, 0, 0, 0, 14));

        Button checkOta = button("التحقق من تحديثات مركز الملك");
        checkOta.setOnClickListener(v -> KingOtaUpdater.checkAndInstall(this, status, token,
                dashboardOwner != null && "owner".equals(dashboardOwner.optString("role"))));
        dashboardContent.addView(checkOta, params(-1, dp(52), 0, 0, 0, 10));

        dashboardContent.addView(text("إدارة الموارد", 19, Color.rgb(177, 135, 255), true),
                params(-1, -2, 0, 12, 0, 6));
        dashboardContent.addView(text("إعداد QEMU الحالي: معالج افتراضي واحد وذاكرة ضيف 256 MiB. تفضيلات الموارد لا تغيّر RAM الهاتف الفعلية، ولم يُربط تغييرها الديناميكي بالمحرك بعد.",
                14, Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 8));

        dashboardContent.addView(text("عدادات النظام والجهاز المضيف", 19,
                Color.rgb(177, 135, 255), true), params(-1, -2, 0, 14, 0, 6));
        hostCountersView = text("", 14, Color.WHITE, false);
        dashboardContent.addView(hostCountersView, params(-1, -2, 0, 0, 0, 6));
        Button refreshHostCounters = button("تحديث عدادات الجهاز والنظام");
        refreshHostCounters.setOnClickListener(v -> updateHostSystemCounters());
        dashboardContent.addView(refreshHostCounters, params(-1, dp(48), 0, 0, 0, 10));
        updateHostSystemCounters();

        Button protection = button("فتح مركز الحماية وفحص التوقيع");
        protection.setOnClickListener(v -> showProtectionSummary());
        dashboardContent.addView(protection, params(-1, dp(52), 0, 0, 0, 10));

        Button refresh = button("تحديث حالة النظام والحسابات");
        refresh.setOnClickListener(v -> loadOwnerData(base));
        dashboardContent.addView(refresh, params(-1, dp(52), 0, 0, 0, 10));

        Button connect = button("الاتصال بخدمة ATAN");
        connect.setOnClickListener(v -> connectManagementService());
        dashboardContent.addView(connect, params(-1, dp(52), 0, 0, 0, 10));

        Button refreshRuntime = button("تحديث حالة النظام والنواة");
        refreshRuntime.setOnClickListener(v -> sendRuntimeCommand(1));
        dashboardContent.addView(refreshRuntime, params(-1, dp(52), 0, 0, 0, 10));

        Button startKernel = button("تشغيل نواة ATAN / QEMU");
        startKernel.setOnClickListener(v -> sendRuntimeCommand(2));
        dashboardContent.addView(startKernel, params(-1, dp(52), 0, 0, 0, 10));

        Button stopKernel = button("إيقاف نواة ATAN / QEMU");
        stopKernel.setOnClickListener(v -> sendRuntimeCommand(3));
        dashboardContent.addView(stopKernel, params(-1, dp(52), 0, 0, 0, 10));

        Button logout = button("تسجيل الخروج");
        logout.setOnClickListener(v -> logout(base));
        dashboardContent.addView(logout, params(-1, dp(52), 0, 0, 0, 10));

        TextView note = text("تُرسل أوامر النواة عبر قناة Binder محمية بصلاحية توقيع التطبيق، وتعيد خدمة ATAN التحقق من رمز جلسة المالك لدى API قبل قبول كل أمر. لا يتجاوز هذا التحكم قيود Android أو صلاحيات النظام.", 14, Color.LTGRAY, false);
        dashboardContent.addView(note, params(-1, -2, 0, 12, 0, 0));
        loadOwnerData(base);
    }

    private void updateHostSystemCounters() {
        if (hostCountersView == null) return;
        String report;
        try {
            android.app.ActivityManager manager =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo memory = new android.app.ActivityManager.MemoryInfo();
            if (manager != null) manager.getMemoryInfo(memory);
            long totalRam = memory == null ? 0L : memory.totalMem;
            long availableRam = memory == null ? 0L : memory.availMem;
            android.os.StatFs storage = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            long totalStorage = storage.getTotalBytes();
            long freeStorage = storage.getAvailableBytes();
            android.os.BatteryManager battery =
                    (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            int batteryPercent = battery == null ? -1
                    : battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
            report = "ذاكرة RAM الكلية: " + android.text.format.Formatter.formatFileSize(this, totalRam)
                    + "\nRAM المتاحة حالياً: " + android.text.format.Formatter.formatFileSize(this, availableRam)
                    + "\nالتخزين الداخلي الكلي: " + android.text.format.Formatter.formatFileSize(this, totalStorage)
                    + "\nالتخزين الداخلي المتاح: " + android.text.format.Formatter.formatFileSize(this, freeStorage)
                    + "\nأنوية CPU المتاحة للتطبيق: " + Runtime.getRuntime().availableProcessors()
                    + "\nمستوى البطارية: " + (batteryPercent < 0 ? "غير متاح" : batteryPercent + "%")
                    + "\nإصدار Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                    + "\n\nهذه عدادات الجهاز المضيف Android؛ ذاكرة الضيف الافتراضي QEMU منفصلة عنها.";
        } catch (Exception error) {
            report = "تعذر قراءة بعض عدادات الجهاز: " + safeMessage(error);
        }
        hostCountersView.setText(report);
    }

    /** Real local checks for package signing, the pinned TLS gateway and API exposure. */
    private void showProtectionSummary() {
        final String systemPackage = getPackageManager().getLaunchIntentForPackage("org.atanos.system") != null
                ? "org.atanos.system" : "org.atanos.system.test";
        final String systemSignature = packageSignatureSha256(systemPackage);
        final String controlSignature = packageSignatureSha256(getPackageName());
        final boolean signaturesMatch = !systemSignature.startsWith("غير متاح")
                && !systemSignature.startsWith("تعذر")
                && systemSignature.equals(controlSignature);
        setStatus("جارٍ فحص التوقيع والاتصال المشفر وإعدادات API...");
        io.execute(() -> {
            String tlsFingerprint;
            try { tlsFingerprint = AtanTlsIdentity.fingerprint(this); }
            catch (Exception error) { tlsFingerprint = "تعذر قراءة الشهادة: " + safeMessage(error); }

            String gatewayState = "غير متحقق";
            try {
                JSONObject health = requestEmbeddedHealth();
                gatewayState = health.optString("status", "استجابة بلا حالة");
            } catch (Exception error) {
                gatewayState = "فشل التحقق: " + safeMessage(error);
            }

            String apiState = "غير متحقق";
            try {
                JSONObject health = request(DEFAULT_API, "GET", "/api/status", null, null);
                apiState = health.optString("status", "استجابة بلا حالة")
                        + " — " + health.optString("api_version", "إصدار API غير معلن");
            } catch (Exception error) {
                apiState = "فشل التحقق: " + safeMessage(error);
            }

            String bindHost = "غير متاح";
            String bindPort = "غير متاح";
            String networkExposure = "غير متاح";
            String passwordHash = "غير متاح";
            String rateLimitStorage = "غير متاح";
            try {
                JSONObject config = request(DEFAULT_API, "GET", "/api/v1/admin/config", token, null);
                JSONObject api = config.optJSONObject("api");
                JSONObject security = config.optJSONObject("security");
                bindHost = api == null ? "غير متاح" : api.optString("bind_host", "غير متاح");
                bindPort = api == null ? "غير متاح" : String.valueOf(api.optInt("port", -1));
                networkExposure = config.optString("network_exposure", "غير معلن");
                passwordHash = security == null ? "غير متاح" : security.optString("password_hash", "غير متاح");
                rateLimitStorage = security == null ? "غير متاح"
                        : security.optString("login_rate_limit_storage", "غير متاح");
            } catch (Exception error) {
                networkExposure = "تعذر قراءة الإعدادات المحمية: " + safeMessage(error);
            }

            final String report = "مركز الحماية — فحوص ATAN الفعلية"
                    + "\n\nسلامة التطبيقين:"
                    + "\nحزمة ATAN OS المفحوصة: " + systemPackage
                    + "\nتوقيع ATAN OS: " + systemSignature
                    + "\nتوقيع King Control: " + controlSignature
                    + "\nتطابق شهادة التوقيع: " + (signaturesMatch ? "نعم" : "غير مؤكد")
                    + "\n\nاتصال الخادم:"
                    + "\nشهادة TLS على هذا الجهاز: " + tlsFingerprint
                    + "\nبوابة HTTPS المثبّتة: " + gatewayState
                    + "\nATAN Server API: " + apiState
                    + "\n\nحدود API:"
                    + "\nعنوان الربط الداخلي: " + bindHost + ":" + bindPort
                    + "\nنطاق الشبكة: " + networkExposure
                    + "\nخوارزمية كلمات المرور: " + passwordHash
                    + "\nتخزين محدد محاولات الدخول: " + rateLimitStorage
                    + "\n\nحدود الفحص: يتحقق هذا المركز من حزم ATAN وبوابة TLS وإعدادات ATAN Server فقط. لا يفحص كل تطبيقات الهاتف أو ملفات Android، ولا يثبت خلو الجهاز من البرمجيات الخبيثة. استخدم Google Play Protect وفحوص Android المدمجة لفحص أوسع.";

            runOnUiThread(() -> {
                if (isFinishing()) return;
                setStatus("اكتمل فحص حماية تطبيقات ATAN واتصال الخادم.");
                new AlertDialog.Builder(this)
                        .setTitle("مركز الحماية")
                        .setMessage(report)
                        .setPositiveButton("إغلاق", null)
                        .show();
            });
        });
    }

    private String packageSignatureSha256(String packageName) {
        try {
            android.content.pm.PackageInfo info;
            if (Build.VERSION.SDK_INT >= 28) {
                info = getPackageManager().getPackageInfo(packageName,
                        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            } else {
                info = getPackageManager().getPackageInfo(packageName,
                        android.content.pm.PackageManager.GET_SIGNATURES);
            }
            android.content.pm.Signature[] signatures;
            if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
                signatures = info.signingInfo.getApkContentsSigners();
            } else {
                signatures = info.signatures;
            }
            if (signatures == null || signatures.length == 0) return "تعذر العثور على شهادة التوقيع";
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray());
            StringBuilder hex = new StringBuilder();
            for (byte value : digest) hex.append(String.format(java.util.Locale.US, "%02x", value & 0xff));
            return hex.toString();
        } catch (Exception error) {
            return "غير متاح: " + safeMessage(error);
        }
    }

    /** Screen 2: account status, recent sign-ins and reviewed moderation actions. */
    private void showCommunityScreen(String base) {
        dashboardContent.removeAllViews();
        dashboardContent.addView(text("الاتصالات والمجتمع", 21, Color.WHITE, true),
                params(-1, -2, 0, 0, 0, 8));
        dashboardContent.addView(text("تعرض هذه الشاشة الحسابات والحضور وسجل الدخول والطلبات والرسائل المرتبطة بحساب الملك فقط. لا تُحمّل الرسائل الخاصة بين المستخدمين الآخرين، ولا تجمع الموقع الدقيق أو محتوى الجهاز أو عنوان IP.",
                14, Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 12));
        Button refresh = button("تحديث الاتصالات والحسابات");
        refresh.setOnClickListener(v -> loadCommunityData(base));
        dashboardContent.addView(refresh, params(-1, dp(50), 0, 0, 0, 10));
        details = text("جارٍ تحميل بيانات المجتمع من ATAN Server…", 14, Color.LTGRAY, false);
        dashboardContent.addView(details, params(-1, -2, 0, 0, 0, 10));
        loadCommunityData(base);
    }

    private void loadCommunityData(String base) {
        setStatus("جارٍ تحميل الطلبات والحسابات والاتصالات...");
        io.execute(() -> {
            try {
                JSONObject usersResult = request(base, "GET", "/api/v1/users", token, null);
                JSONObject eventsResult = request(base, "GET", "/api/v1/admin/connections", token, null);
                JSONObject auditResult = request(base, "GET", "/api/v1/admin/audit", token, null);
                JSONObject requestsResult = request(base, "GET", "/api/v1/requests", token, null);
                // This endpoint returns only messages sent to or from the authenticated owner.
                JSONObject messagesResult = request(base, "GET", "/api/v1/messages", token, null);
                JSONArray users = usersResult.optJSONArray("users");
                JSONArray events = eventsResult.optJSONArray("events");
                JSONArray audit = auditResult.optJSONArray("entries");
                JSONArray requests = requestsResult.optJSONArray("requests");
                JSONArray messages = messagesResult.optJSONArray("messages");
                JSONArray onlineUsers = eventsResult.optJSONArray("online_users");
                runOnUiThread(() -> {
                    if (dashboardContent == null) return;
                    dashboardContent.removeAllViews();
                    int totalUsers = users == null ? 0 : users.length();
                    int onlineCount = onlineUsers == null ? 0 : onlineUsers.length();
                    int requestCount = requests == null ? 0 : requests.length();
                    int messageCount = messages == null ? 0 : messages.length();
                    int signInCount = events == null ? 0 : events.length();
                    dashboardContent.addView(text("ملخص الاتصالات والمجتمع"
                                    + "\nالحسابات: " + totalUsers
                                    + "   •   المتصلون الآن: " + onlineCount
                                    + "\nالرسائل: " + messageCount
                                    + "   •   الطلبات: " + requestCount
                                    + "\nأحداث الدخول: " + signInCount,
                            16, Color.WHITE, true), params(-1, -2, 0, 0, 0, 14));
                    LinearLayout accountActions = new LinearLayout(KingControlActivity.this);
                    accountActions.setOrientation(LinearLayout.HORIZONTAL);
                    Button createUser = button("إنشاء حساب");
                    Button sendMessage = button("إرسال رسالة");
                    accountActions.addView(createUser, new LinearLayout.LayoutParams(0, dp(48), 1f));
                    accountActions.addView(sendMessage, new LinearLayout.LayoutParams(0, dp(48), 1f));
                    dashboardContent.addView(accountActions, params(-1, dp(50), 0, 0, 0, 10));
                    createUser.setOnClickListener(v -> showCreateUserDialog(base));
                    sendMessage.setOnClickListener(v -> showSendMessageDialog(base));
                    dashboardContent.addView(text("المراسلات مع حساب الملك", 19,
                            Color.rgb(177, 135, 255), true), params(-1, -2, 0, 4, 0, 8));
                    if (messages != null && messages.length() > 0) {
                        for (int i = 0; i < messages.length(); i++) {
                            JSONObject message = messages.optJSONObject(i);
                            if (message == null) continue;
                            String messageInfo = "من: " + message.optString("sender")
                                    + "   ←   إلى: " + message.optString("recipient")
                                    + "\n" + message.optString("body")
                                    + "\nوقت الإرسال: " + message.optLong("created_at");
                            dashboardContent.addView(text(messageInfo, 14, Color.WHITE, false),
                                    params(-1, -2, 0, 4, 0, 8));
                        }
                    } else {
                        dashboardContent.addView(text("لا توجد رسائل مرتبطة بحساب الملك حالياً.",
                                14, Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 8));
                    }
                    dashboardContent.addView(text("صندوق طلبات المستخدمين المركزي", 19, Color.rgb(177, 135, 255), true),
                            params(-1, -2, 0, 0, 0, 8));
                    if (requests != null && requests.length() > 0) {
                        for (int i = 0; i < requests.length(); i++) {
                            JSONObject item = requests.optJSONObject(i);
                            if (item == null) continue;
                            long requestId = item.optLong("id");
                            String requestInfo = "#" + requestId + " — " + item.optString("title")
                                    + "\nمن الحساب: " + item.optString("username")
                                    + "\nالتصنيف: " + item.optString("category")
                                    + "\nالحالة: " + requestStatusLabel(item.optString("status"))
                                    + "\nالتفاصيل: " + item.optString("body")
                                    + (item.optString("owner_note").isEmpty() ? "" :
                                       "\nملاحظة الملك: " + item.optString("owner_note"));
                            dashboardContent.addView(text(requestInfo, 14, Color.WHITE, false),
                                    params(-1, -2, 0, 8, 0, 6));
                            LinearLayout actions = new LinearLayout(this);
                            actions.setOrientation(LinearLayout.HORIZONTAL);
                            addRequestAction(actions, "مراجعة", base, requestId, "reviewing");
                            addRequestAction(actions, "قبول", base, requestId, "approved");
                            addRequestAction(actions, "رفض", base, requestId, "rejected");
                            addRequestAction(actions, "إكمال", base, requestId, "completed");
                            dashboardContent.addView(actions, params(-1, dp(46), 0, 0, 0, 12));
                        }
                    } else {
                        dashboardContent.addView(text("لا توجد طلبات جديدة في مركز الملك.", 14, Color.LTGRAY, false),
                                params(-1, -2, 0, 0, 0, 8));
                    }
                    dashboardContent.addView(text("الحسابات والصلاحيات", 19, Color.rgb(177, 135, 255), true),
                            params(-1, -2, 0, 12, 0, 8));
                    if (users != null) for (int i = 0; i < users.length(); i++) {
                        JSONObject item = users.optJSONObject(i);
                        if (item == null) continue;
                        String username = item.optString("username");
                        boolean isOwner = "owner".equals(item.optString("role"));
                        boolean blocked = item.optInt("is_blocked", 0) == 1;
                        String label = username + " — " + item.optString("role")
                                + (blocked ? " — مقيّد" : " — غير مقيّد");
                        dashboardContent.addView(text(label, 15, Color.WHITE, true),
                                params(-1, -2, 0, 4, 0, 4));
                        if (!isOwner) {
                            LinearLayout userActions = new LinearLayout(KingControlActivity.this);
                            userActions.setOrientation(LinearLayout.HORIZONTAL);
                            Button action = button(blocked ? "رفع التقييد" : "تقييد");
                            Button delete = button("حذف الحساب");
                            userActions.addView(action, new LinearLayout.LayoutParams(0, dp(44), 1f));
                            userActions.addView(delete, new LinearLayout.LayoutParams(0, dp(44), 1f));
                            action.setOnClickListener(v -> confirmAccountAction(base, username, !blocked));
                            delete.setOnClickListener(v -> confirmDeleteAccount(base, username));
                            dashboardContent.addView(userActions, params(-1, dp(46), 0, 0, 0, 8));
                        }
                    }
                    dashboardContent.addView(text("المستخدمون المتصلون الآن", 19,
                            Color.rgb(177, 135, 255), true), params(-1, -2, 0, 14, 0, 8));
                    if (onlineUsers != null && onlineUsers.length() > 0) {
                        for (int i = 0; i < onlineUsers.length(); i++) {
                            JSONObject online = onlineUsers.optJSONObject(i);
                            if (online != null) dashboardContent.addView(text(
                                    online.optString("display_name", online.optString("username"))
                                    + " — متصل الآن — آخر إشارة: " + online.optLong("last_seen"),
                                    14, Color.WHITE, false), params(-1, -2, 0, 2, 0, 4));
                        }
                    } else dashboardContent.addView(text("لا يوجد مستخدمون نشطون الآن.", 14,
                            Color.LTGRAY, false), params(-1, -2, 0, 0, 0, 8));
                    dashboardContent.addView(text("سجل آخر عمليات الدخول", 19,
                            Color.rgb(177, 135, 255), true), params(-1, -2, 0, 14, 0, 8));
                    if (events != null && events.length() > 0) {
                        for (int i = 0; i < events.length(); i++) {
                            JSONObject event = events.optJSONObject(i);
                            if (event != null) dashboardContent.addView(text(
                                    event.optString("username", "حساب محذوف") + " — "
                                    + event.optString("event") + " — "
                                    + event.optLong("created_at"), 13, Color.LTGRAY, false),
                                    params(-1, -2, 0, 2, 0, 4));
                        }
                    } else dashboardContent.addView(text("لا توجد أحداث دخول مسجلة بعد.", 14, Color.LTGRAY, false),
                            params(-1, -2, 0, 0, 0, 8));
                    dashboardContent.addView(text("سجل إجراءات المالك", 19, Color.rgb(177, 135, 255), true),
                            params(-1, -2, 0, 14, 0, 8));
                    if (audit != null) for (int i = 0; i < audit.length(); i++) {
                        JSONObject entry = audit.optJSONObject(i);
                        if (entry != null) dashboardContent.addView(text(
                                entry.optString("actor", "المالك") + " — "
                                + entry.optString("action") + " — "
                                + entry.optLong("created_at"), 13, Color.LTGRAY, false),
                                params(-1, -2, 0, 2, 0, 4));
                    }
                    dashboardContent.addView(text(eventsResult.optString("privacy",
                            "بيانات النشاط محدودة ومرتبطة بإدارة الحسابات."), 12, Color.GRAY, false),
                            params(-1, -2, 0, 12, 0, 8));
                    Button back = button("العودة إلى النظام والتطبيق");
                    back.setOnClickListener(v -> showSystemScreen(base));
                    dashboardContent.addView(back, params(-1, dp(48), 0, 10, 0, 8));
                    setStatus("تم تحميل الطلبات والحسابات وسجل الدخول من الخادم.");
                });
            } catch (Exception e) {
                runOnUiThread(() -> setStatus("تعذر تحميل بيانات المجتمع: " + safeMessage(e)));
            }
        });
    }

    private void showCreateUserDialog(String base) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(8), dp(4), dp(8), dp(4));
        EditText username = field("اسم المستخدم", "");
        EditText displayName = field("الاسم الظاهر", "");
        EditText password = field("كلمة مرور قوية (12 محرفاً على الأقل)", "");
        password.setInputType(129);
        form.addView(username, params(-1, dp(52), 0, 4, 0, 8));
        form.addView(displayName, params(-1, dp(52), 0, 0, 0, 8));
        form.addView(password, params(-1, dp(52), 0, 0, 0, 4));
        new AlertDialog.Builder(this).setTitle("إنشاء حساب مستخدم")
                .setView(form).setNegativeButton("إلغاء", null)
                .setPositiveButton("إنشاء", (dialog, which) -> {
                    String name = username.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                    String display = displayName.getText().toString().trim();
                    String secret = password.getText().toString();
                    if (name.isEmpty() || name.length() > 32 || secret.length() < 12 || secret.length() > 256) {
                        setStatus("بيانات الحساب غير صالحة: اسم حتى 32 محرفاً وكلمة مرور من 12 إلى 256 محرفاً.");
                        return;
                    }
                    io.execute(() -> {
                        try {
                            JSONObject body = new JSONObject().put("username", name)
                                    .put("display_name", display.isEmpty() ? name : display)
                                    .put("password", secret);
                            request(base, "POST", "/api/v1/users", token, body);
                            runOnUiThread(() -> {
                                setStatus("تم إنشاء الحساب في ATAN Server.");
                                loadCommunityData(base);
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> setStatus("تعذر إنشاء الحساب: " + safeMessage(error)));
                        }
                    });
                }).show();
    }

    private void confirmDeleteAccount(String base, String username) {
        new AlertDialog.Builder(this).setTitle("حذف حساب المستخدم")
                .setMessage("سيُحذف حساب " + username + " وتُحذف مراسلاته المرتبطة به. لا يمكن التراجع عن هذا الإجراء.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حذف نهائياً", (dialog, which) -> io.execute(() -> {
                    try {
                        request(base, "DELETE", "/api/v1/users/" + Uri.encode(username), token, null);
                        runOnUiThread(() -> {
                            setStatus("تم حذف الحساب من ATAN Server.");
                            loadCommunityData(base);
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> setStatus("تعذر حذف الحساب: " + safeMessage(error)));
                    }
                })).show();
    }

    private void showSendMessageDialog(String base) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(8), dp(4), dp(8), dp(4));
        EditText recipient = field("اسم حساب المستلم", "");
        EditText body = new EditText(this);
        body.setHint("اكتب الرسالة");
        body.setMinLines(3);
        body.setGravity(Gravity.TOP | Gravity.START);
        form.addView(recipient, params(-1, dp(52), 0, 4, 0, 8));
        form.addView(body, params(-1, dp(120), 0, 0, 0, 4));
        new AlertDialog.Builder(this).setTitle("إرسال رسالة عبر ATAN Server")
                .setView(form).setNegativeButton("إلغاء", null)
                .setPositiveButton("إرسال", (dialog, which) -> {
                    String target = recipient.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                    String message = body.getText().toString().trim();
                    if (target.isEmpty() || message.isEmpty() || message.length() > 4000) {
                        setStatus("أدخل مستلماً ورسالة لا تتجاوز 4000 محرف.");
                        return;
                    }
                    io.execute(() -> {
                        try {
                            request(base, "POST", "/api/v1/messages", token,
                                    new JSONObject().put("recipient", target).put("body", message));
                            runOnUiThread(() -> {
                                setStatus("تم إرسال الرسالة عبر ATAN Server.");
                                loadCommunityData(base);
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> setStatus("تعذر إرسال الرسالة: " + safeMessage(error)));
                        }
                    });
                }).show();
    }

    private String requestStatusLabel(String status) {
        if ("open".equals(status)) return "جديد";
        if ("reviewing".equals(status)) return "قيد المراجعة";
        if ("approved".equals(status)) return "مقبول";
        if ("rejected".equals(status)) return "مرفوض";
        if ("completed".equals(status)) return "مكتمل";
        return status;
    }

    private void addRequestAction(LinearLayout actions, String label, String base,
                                  long requestId, String nextStatus) {
        Button action = button(label);
        action.setTextSize(10);
        action.setPadding(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
        lp.setMargins(dp(2), 0, dp(2), 0);
        action.setOnClickListener(v -> confirmRequestStatus(base, requestId, nextStatus));
        actions.addView(action, lp);
    }

    private void confirmRequestStatus(String base, long requestId, String nextStatus) {
        EditText note = new EditText(this);
        note.setHint("ملاحظة للمتقدم (اختيارية)");
        new AlertDialog.Builder(this).setTitle("تحديث حالة الطلب #" + requestId)
                .setView(note).setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", (dialog, which) -> {
                    io.execute(() -> {
                        try {
                            JSONObject body = new JSONObject().put("status", nextStatus)
                                    .put("owner_note", note.getText().toString().trim());
                            request(base, "POST", "/api/v1/admin/requests/" + requestId + "/status",
                                    token, body);
                            runOnUiThread(() -> loadCommunityData(base));
                        } catch (Exception e) {
                            runOnUiThread(() -> setStatus("تعذر تحديث الطلب: " + safeMessage(e)));
                        }
                    });
                }).show();
    }

    private void confirmAccountAction(String base, String username, boolean block) {
        String title = block ? "تأكيد تقييد الحساب" : "تأكيد رفع التقييد";
        String message = block
                ? "سيُمنع الحساب " + username + " من الدخول وتُرفض جلساته الحالية. هل راجعت البلاغ وتؤكد القرار؟"
                : "هل تؤكد السماح للحساب " + username + " بالدخول مجدداً؟";
        EditText reason = new EditText(this);
        reason.setHint(block ? "سبب التقييد" : "سبب رفع التقييد");
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setView(reason)
                .setNegativeButton("إلغاء", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("تأكيد", (dialog, which) ->
                        setAccountBlocked(base, username, block, reason.getText().toString().trim()))
                .show();
    }

    private void setAccountBlocked(String base, String username, boolean blocked, String reason) {
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("blocked", blocked)
                        .put("reason", reason);
                request(base, "POST", "/api/v1/admin/users/" + Uri.encode(username) + "/block",
                        token, body);
                runOnUiThread(() -> {
                    setStatus(blocked ? "تم تقييد الحساب من خلال ATAN Server" : "تم رفع التقييد من خلال ATAN Server");
                    loadCommunityData(base);
                });
            } catch (Exception e) {
                runOnUiThread(() -> setStatus("تعذر تغيير حالة الحساب: " + safeMessage(e)));
            }
        });
    }

    private void startEmbeddedServer() {
        try {
            Intent intent = new Intent(this, EmbeddedServerService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
            setStatus("تم إرسال طلب تشغيل بوابة HTTPS؛ جارٍ فحص المنفذ...");
            new Handler(Looper.getMainLooper()).postDelayed(this::probeEmbeddedServer, 900);
        } catch (Exception e) {
            setStatus("تعذر تشغيل الخادم: " + safeMessage(e));
        }
    }

    private void stopEmbeddedServer() {
        boolean stopped = stopService(new Intent(this, EmbeddedServerService.class));
        setStatus(stopped ? "تم طلب إيقاف الخادم الداخلي" : "الخادم غير مشغّل أو يجري إيقافه");
        String report = "حالة الخادم: متوقف أو جارٍ الإيقاف.\nلن تستقبل الأجهزة اتصالات حتى تعيد تشغيله.";
        if (serverDetails != null) serverDetails.setText(report);
        else if (details != null) details.setText(report);
    }

    private void probeEmbeddedServer() {
        setStatus("جارٍ فحص الخادم المركزي...");
        io.execute(() -> {
            Exception last = null;
            for (int attempt = 0; attempt < 6; attempt++) {
                try {
                    JSONObject health = requestEmbeddedHealth();
                    JSONArray addresses = health.optJSONArray("addresses");
                    StringBuilder report = new StringBuilder();
                    report.append("حالة الخادم: ").append(health.optString("status", "غير معروفة"));
                    report.append("\nالمنفذ: ").append(health.optInt("port", EmbeddedServerService.PORT));
                    report.append("\nالتشفير: HTTPS / TLS 1.3 أو TLS 1.2");
                    report.append("\nبصمة شهادة الخادم: ").append(health.optString("tls_fingerprint", "غير متاحة"));
                    report.append("\nنطاق الاستماع: جميع واجهات الشبكة المتاحة (Wi-Fi وIPv6 عند توفره)");
                    report.append("\nالوصول من الإنترنت يعتمد على عنوان عام قابل للوصول وعدم حجب المنفذ من شركة الاتصال أو الموجّه.");
                    report.append("\nالاكتشاف التلقائي: DNS-SD / _atan-central._tcp.");
                    report.append("\n\nعناوين الاتصال المحتملة:");
                    if (addresses == null || addresses.length() == 0) {
                        report.append("\nلم يُكتشف عنوان شبكة حالياً. تأكد من تشغيل Wi-Fi أو Ethernet.");
                    } else {
                        for (int i = 0; i < addresses.length(); i++) {
                            String ip = addresses.optString(i);
                            String host = ip.contains(":") ? "[" + ip + "]" : ip;
                            report.append("\nقاعدة API الآمنة: https://").append(host).append(":")
                                    .append(EmbeddedServerService.PORT);
                            report.append("\nفحص الخادم: https://").append(host).append(":")
                                    .append(EmbeddedServerService.PORT).append("/health");
                        }
                    }
                    report.append("\n\nهذا الفحص يثبت استجابة الخادم من داخل الهاتف فقط. يلزم اختبار جهاز ثانٍ على شبكة Wi-Fi نفسها.");
                    final String result = report.toString();
                    runOnUiThread(() -> {
                        status.setText("الخادم يستجيب محلياً");
                        if (serverDetails != null) serverDetails.setText(result); else if (details != null) details.setText(result);
                    });
                    return;
                } catch (Exception e) {
                    last = e;
                    try { Thread.sleep(500); } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt(); break;
                    }
                }
            }
            final String error = last == null ? "لم تصل استجابة" : safeMessage(last);
            runOnUiThread(() -> {
                status.setText("لم يتأكد تشغيل الخادم");
                if (serverDetails != null) serverDetails.setText("تعذر فحص المنفذ " + EmbeddedServerService.PORT + ": " + error
                        + "\nافتح إشعار ATAN Server وتأكد من عدم وجود خدمة أخرى تستخدم المنفذ.");
                else if (details != null) details.setText("تعذر فحص المنفذ " + EmbeddedServerService.PORT + ": " + error);
            });
        });
    }

    private JSONObject requestEmbeddedHealth() throws Exception {
        URL url = new URL("https://127.0.0.1:" + EmbeddedServerService.PORT + "/health");
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setSSLSocketFactory(AtanTlsIdentity.pinnedClientContext(this).getSocketFactory());
        connection.setHostnameVerifier((host, session) ->
                "127.0.0.1".equals(host) || "localhost".equals(host));
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(5000);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", "application/json");
        int code = connection.getResponseCode();
        InputStream stream = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
        } finally {
            connection.disconnect();
        }
        JSONObject result = new JSONObject(body.toString());
        if (code < 200 || code >= 300) {
            throw new IllegalStateException(result.optString("error", "HTTP " + code));
        }
        return result;
    }

    private void connectManagementService() {
        try {
            if (bound && serviceMessenger != null) return;
            if (bound) {
                try { unbindService(serviceConnection); } catch (Exception ignored) { }
                bound = false;
                serviceMessenger = null;
            }
            // Prefer the production ATAN OS package when both release and test builds are installed.
            String targetPackage = getPackageManager().getLaunchIntentForPackage("org.atanos.system") != null
                    ? "org.atanos.system" : "org.atanos.system.test";
            Intent start = new Intent();
            start.setClassName(targetPackage, "org.atanos.mobile.AtanService");
            start.setAction("org.atanos.mobile.action.START_ATAN");
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(start); else startService(start);
            Intent bind = new Intent();
            bind.setClassName(targetPackage, "org.atanos.mobile.AtanService");
            bound = bindService(bind, serviceConnection, Context.BIND_AUTO_CREATE);
            setStatus(bound ? "جارٍ ربط قناة الإدارة المحمية" : "تعذر ربط خدمة الإدارة");
        } catch (Exception e) {
            setStatus("تعذر بدء خدمة ATAN: " + safeMessage(e));
        }
    }

    private void sendRuntimeCommand(int command) {
        if (serviceMessenger == null) {
            setStatus("قناة الإدارة غير متصلة. اضغط الاتصال بخدمة ATAN أولاً.");
            return;
        }
        try {
            if (token == null || token.length() < 24) {
                setStatus("لا توجد جلسة مالك صالحة؛ أعد تسجيل الدخول.");
                return;
            }
            Message msg = Message.obtain(null, command);
            Bundle data = new Bundle();
            data.putString("owner_token", token);
            msg.setData(data);
            msg.replyTo = replyMessenger;
            serviceMessenger.send(msg);
            setStatus("تم إرسال الأمر إلى خدمة ATAN");
        } catch (Exception e) {
            setStatus("فشل إرسال الأمر: " + safeMessage(e));
        }
    }

    private void loadOwnerData(String base) {
        setStatus("جارٍ تحديث مراقبة النظام والخدمات...");
        io.execute(() -> {
            try {
                JSONObject health = request(base, "GET", "/api/status", null, null);
                JSONObject me = request(base, "GET", "/api/v1/me", token, null);
                JSONObject setup = request(base, "GET", "/api/v1/setup-status", null, null);
                JSONObject overview = request(base, "GET", "/api/v1/admin/overview", token, null);
                JSONArray services = overview.optJSONArray("managed_services");
                StringBuilder out = new StringBuilder();
                out.append("مركز ATAN Server — لوحة الملك");
                out.append("\nحالة API: ").append(health.optString("status", "غير معروفة"));
                out.append("\nحساب المالك: ").append(me.getJSONObject("user").optString("username"));
                out.append("\nعدد الحسابات: ").append(setup.optInt("user_count"));
                out.append("\nوضع النظام: ").append("maintenance".equals(overview.optString("mode")) ? "صيانة" : "نشط");
                out.append("\nمدة تشغيل الخادم: ").append(overview.optLong("uptime_seconds")).append(" ثانية");
                out.append("\n\nمراقبة الخدمات — المعرفات الثابتة:");
                if (services != null) for (int i = 0; i < services.length(); i++) {
                    JSONObject service = services.optJSONObject(i);
                    if (service == null) continue;
                    String state = service.optString("status", "not_reported");
                    String label = "online".equals(state) ? "متصل" :
                            "offline".equals(state) ? "منقطع" : "لم يرسل إشارة تحقق";
                    out.append("\n").append(service.optString("service_id")).append(" — ")
                            .append(service.optString("name")).append(" — ").append(label);
                    if (service.optLong("last_seen") > 0) {
                        out.append(" — آخر إشارة: ").append(service.optLong("last_seen"));
                    }
                }
                out.append("\n\nلا تُعرض أي خدمة على أنها متصلة دون إشارة تحقق حديثة.");
                runOnUiThread(() -> {
                    status.setText("تم تحديث بيانات الخادم. حالة كل خدمة معروضة كما أبلغ عنها الخادم.");
                    details.setText(out.toString());
                });
            } catch (Exception e) {
                runOnUiThread(() -> setStatus("فشل تحديث البيانات: " + safeMessage(e)));
            }
        });
    }

    private void logout(String base) {
        io.execute(() -> {
            try { request(base, "POST", "/api/v1/logout", token, new JSONObject()); }
            catch (Exception ignored) { }
            TokenStore.clear(this);
            token = null;
            runOnUiThread(() -> buildLoginScreen());
        });
    }

    private JSONObject request(String base, String method, String path, String bearer, JSONObject body) throws Exception {
        URL url = new URL(base + path);
        if (!"https".equalsIgnoreCase(url.getProtocol())
                || !("127.0.0.1".equals(url.getHost()) || "localhost".equalsIgnoreCase(url.getHost()))
                || url.getPort() != EmbeddedServerService.PORT) {
            throw new SecurityException("يُسمح فقط ببوابة ATAN المحلية المشفرة HTTPS.");
        }
        HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
        c.setSSLSocketFactory(AtanTlsIdentity.pinnedClientContext(this).getSocketFactory());
        c.setHostnameVerifier((host, session) -> "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host));
        c.setRequestMethod(method);
        c.setConnectTimeout(3500);
        c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line; while ((line = reader.readLine()) != null) text.append(line);
        } finally { c.disconnect(); }
        JSONObject result = new JSONObject(text.toString());
        if (code < 200 || code >= 300) {
            throw new IllegalStateException(result.optString("message", result.optString("error", "HTTP " + code)));
        }
        return result;
    }

    private String apiBase() {
        String value = apiInput.getText().toString().trim();
        if (value.isEmpty()) value = DEFAULT_API;
        if (!(value.equals("https://127.0.0.1:" + EmbeddedServerService.PORT)
                || value.equals("https://localhost:" + EmbeddedServerService.PORT))) {
            throw new IllegalArgumentException("يُسمح فقط بعنوان HTTPS المحلي لخادم ATAN على المنفذ 18765.");
        }
        return value;
    }

    private void addLabel(String value) {
        root.addView(text(value, 14, Color.LTGRAY, true), params(-1, -2, 0, 4, 0, 4));
    }
    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setSingleLine(true); e.setHint(hint); e.setText(value);
        e.setTextColor(Color.WHITE); e.setHintTextColor(Color.GRAY);
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(93, 226, 195)));
        e.setTextDirection(View.TEXT_DIRECTION_LTR);
        return e;
    }
    private Button button(String value) {
        Button b = new Button(this); b.setText(value); b.setTextColor(Color.WHITE);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(93, 226, 195)));
        return b;
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.RIGHT); t.setTextDirection(View.TEXT_DIRECTION_RTL);
        return t;
    }
    private LinearLayout.LayoutParams params(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b); return p;
    }
    private int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density + 0.5f); }
    private void setStatus(String value) { runOnUiThread(() -> { if (status != null) status.setText(value); }); }
    private String safeMessage(Exception e) { return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }

    @Override protected void onDestroy() {
        stopServerMetricsPolling();
        super.onDestroy();
        if (bound) { try { unbindService(serviceConnection); } catch (Exception ignored) { } }
        io.shutdownNow();
    }
}

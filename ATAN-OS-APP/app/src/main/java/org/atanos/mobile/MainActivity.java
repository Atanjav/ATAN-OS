package org.atanos.mobile;

import androidx.fragment.app.FragmentActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import org.json.JSONArray;
import org.json.JSONObject;

import android.app.DownloadManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.os.StatFs;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.database.Cursor;
import android.util.Base64;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.SslErrorHandler;
import android.net.http.SslError;
import android.widget.Toast;
import android.text.InputType;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import javax.net.ssl.HttpsURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Locale;

// ATAN OS Mobile dashboard revision 0.7.0
public class MainActivity extends FragmentActivity {
    private static final String REPO_API = "https://api.github.com/repos/Atanjav/atan-done-android";
    private static final String SOURCE_ZIP = "https://github.com/Atanjav/atan-done-android/archive/refs/heads/feature/atan-os-android-app.zip";
    private static final int BG = 0xFF160D27, PANEL = 0xFF21143A, PANEL2 = 0xFF2B1B49;
    private static final int ACCENT = 0xFFB58CFF, WHITE = 0xFFF4F0FF, MUTED = 0xFFC8B9DD;
    private LinearLayout page;
    private TextView status;
    private boolean ownerSession = false;
    private boolean guestSession = false;
    private boolean guestPreview = false;
    private SharedPreferences ownerPrefs;
    // User profile is local presentation data, independent from the owner account/session.
    private SharedPreferences profilePrefs;
    private static final int PROFILE_PHOTO_REQUEST = 7401;
    private Uri pendingProfilePhotoUri;
    private volatile String atanServerToken = null;
    private volatile String atanServerRole = null;
    private volatile String atanServerUsername = null;
    private final Handler presenceHandler = new Handler(Looper.getMainLooper());
    private final Runnable presenceHeartbeat = new Runnable() {
        @Override public void run() {
            if (atanServerToken == null) return;
            sendPresenceUpdate("heartbeat");
            presenceHandler.postDelayed(this, 30000);
        }
    };

    private void startPresenceHeartbeat() {
        presenceHandler.removeCallbacks(presenceHeartbeat);
        if (atanServerToken != null) {
            sendPresenceUpdate("heartbeat");
            presenceHandler.postDelayed(presenceHeartbeat, 30000);
        }
    }

    private void stopPresenceHeartbeat() {
        presenceHandler.removeCallbacks(presenceHeartbeat);
        if (atanServerToken != null) sendPresenceUpdate("offline");
    }

    private void sendPresenceUpdate(String action) {
        final String token = atanServerToken;
        final String base = atanServerBaseUrl;
        if (token == null) return;
        new Thread(() -> {
            try {
                atanApiRequest(base, "POST", "/api/v1/presence/" + action, token, new JSONObject());
            } catch (Exception error) {
                android.util.Log.i("ATAN_PRESENCE", "Presence update unavailable", error);
            }
        }, "atan-user-presence").start();
    }

    @Override protected void onResume() {
        super.onResume();
        if (atanServerToken != null) startPresenceHeartbeat();
    }

    @Override protected void onPause() {
        stopPresenceHeartbeat();
        super.onPause();
    }
    private String atanServerBaseUrl = "https://127.0.0.1:18765";
    private WebView browserView;
    private EditText browserAddress;
    private TextView kernelOutputView;
    private final StringBuilder kernelLog = new StringBuilder();

    private int dp(float value) { return (int)(value * getResources().getDisplayMetrics().density + 0.5f); }

    @Override public void onBackPressed() {
        if (browserView != null && browserView.canGoBack()) {
            browserView.goBack();
            return;
        }
        if (browserView != null) {
            browserView.stopLoading();
            browserView.destroy();
            browserView = null;
        }
        if (guestPreview && ownerSession) {
            guestPreview = false;
            guestSession = false;
            showHome();
            return;
        }
        super.onBackPressed();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        ownerPrefs = getSharedPreferences("atan_owner_account", MODE_PRIVATE);
        profilePrefs = getSharedPreferences("atan_user_profile", MODE_PRIVATE);
        AtanService.start(this);
        startCentralGateway();
        startPage("تهيئة ATAN OS", "التحقق من الملف الشخصي المحلي…");
        status.setText("جارٍ التحقق من وجود ملفك الشخصي.");
        if (profilePrefs.getBoolean("profile_created", false)) showHome();
        else showCreateProfile();
    }

    /** Start the signature-protected TLS gateway shipped with King Control Center. */
    private void startCentralGateway() {
        try {
            // Prefer the production package when both release and test builds are installed.
            String controlPackage = getPackageManager().getLaunchIntentForPackage("org.atanos.controlcenter") != null
                    ? "org.atanos.controlcenter" : "org.atanos.controlcenter.test";
            Intent intent = new Intent();
            intent.setClassName(controlPackage, "org.atanos.controlcenter.EmbeddedServerService");
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
        } catch (Exception error) {
            android.util.Log.e("ATAN_OS", "Unable to start central HTTPS gateway", error);
            if (status != null) status.setText("بوابة HTTPS المركزية غير متاحة. تأكد من تثبيت ATAN King Control Center.");
        }
    }

    private void resolveInitialScreen() {
        new Thread(() -> {
            Exception lastError = null;
            for (int attempt = 0; attempt < 30; attempt++) {
                try {
                    JSONObject setup = atanApiRequest("https://127.0.0.1:18765",
                        "GET", "/api/v1/setup-status", null, null);
                    boolean ownerExists = setup.optBoolean("owner_exists", false);
                    runOnUiThread(() -> {
                        if (isFinishing()) return;
                        if (ownerExists) restoreOwnerSession();
                        else showCreateOwner();
                    });
                    return;
                } catch (Exception error) {
                    lastError = error;
                    try { Thread.sleep(500); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
            final String reason = lastError == null ? "الخادم لم يستجب" : lastError.getMessage();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                startPage("تعذر فحص حساب ATAN", "لم يتم اتخاذ قرار إنشاء حساب أو تسجيل دخول دون قراءة قاعدة البيانات.");
                addCard("حالة الخدمة", reason == null ? "خطأ غير معروف" : reason);
                addAction("إعادة فحص الخدمة", this::resolveInitialScreen);
                status.setText("تحقق من إشعار خدمة ATAN ثم أعد المحاولة.");
            });
        }, "atan-first-run-check").start();
    }

    /** Restore only a server-validated owner session, then require local biometric verification. */
    private void restoreOwnerSession() {
        new Thread(() -> {
            String token = SecureSessionStore.loadToken(this);
            if (token == null || token.isEmpty()) {
                runOnUiThread(() -> {
                    if (!isFinishing()) showLocked();
                });
                return;
            }
            String base = SecureSessionStore.baseUrl(this, "https://127.0.0.1:18765");
            if ("http://127.0.0.1:8765".equals(base) || "http://localhost:8765".equals(base)) {
                base = "https://127.0.0.1:18765";
            }
            try {
                JSONObject me = atanApiRequest(base, "GET", "/api/v1/me", token, null);
                JSONObject account = me.getJSONObject("user");
                if (!"owner".equals(account.optString("role"))) {
                    SecureSessionStore.clear(this);
                    runOnUiThread(() -> {
                        if (!isFinishing()) showLocked();
                    });
                    return;
                }
                atanServerBaseUrl = base;
                atanServerToken = token;
                atanServerRole = "owner";
                atanServerUsername = account.optString("username", SecureSessionStore.username(this));
                startPresenceHeartbeat();
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        status.setText("تم التحقق من جلسة الملك لدى الخادم. أكّد هويتك لفتح لوحة الإدارة.");
                        authenticateOwner(false);
                    }
                });
            } catch (Exception error) {
                // A gateway timeout or temporary service startup failure must never erase
                // the owner's encrypted local session. Only a confirmed non-owner identity
                // above clears it; the user can retry validation or sign in again.
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        showLocked();
                        addAction("إعادة محاولة استعادة جلسة الملك", this::restoreOwnerSession);
                        status.setText("تعذر التحقق من جلسة الملك حالياً. بقيت الجلسة المحفوظة كما هي؛ تحقق من ATAN Service وATAN Server ثم أعد المحاولة. " +
                                (error.getMessage() == null ? "" : error.getMessage()));
                    }
                });
            }
        }, "atan-owner-session-restore").start();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PROFILE_PHOTO_REQUEST || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri selected = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(selected,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Some document providers do not offer persistable grants; retain the URI and fall back gracefully.
        }
        pendingProfilePhotoUri = selected;
        if (status != null) status.setText("تم اختيار الصورة. اضغط حفظ الملف الشخصي لإكمال العملية.");
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this);
        v.setText(value); v.setTextSize(size); v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL); v.setPadding(0, dp(3), 0, dp(3));
        v.setTextDirection(TextView.TEXT_DIRECTION_FIRST_STRONG);
        return v;
    }

    private void startPage(String title, String subtitle) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(18), dp(18), dp(28));
        page.setBackgroundColor(BG);
        scroll.addView(page);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        if ((ownerSession || guestSession) && !guestPreview) {
            Button menu = new Button(this);
            menu.setText("☰  القائمة");
            menu.setTextSize(12);
            menu.setAllCaps(false);
            menu.setTextColor(ACCENT);
            menu.setBackgroundTintList(android.content.res.ColorStateList.valueOf(PANEL2));
            FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(-2, dp(44), Gravity.TOP | Gravity.RIGHT);
            mp.setMargins(0, dp(8), dp(10), 0);
            root.addView(menu, mp);
            addNavigation(root);
            menu.setOnClickListener(v -> {
                View drawer = root.findViewWithTag("atan_navigation_drawer");
                if (drawer != null) drawer.setVisibility(drawer.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            });
            page.setPadding(dp(18), dp(58), dp(18), dp(28));
        }

        TextView brand = text("ATAN OS  •  نظام أتان", 17, ACCENT);
        brand.setGravity(Gravity.CENTER);
        brand.setTypeface(null, Typeface.BOLD);
        page.addView(brand);
        TextView heading = text(title, 25, WHITE);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, dp(10), 0, dp(2));
        heading.setTypeface(null, Typeface.BOLD);
        page.addView(heading);
        TextView sub = text(subtitle, 14, MUTED);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 0, 0, dp(10));
        page.addView(sub);
        status = text("جاهز", 13, ACCENT);
        status.setPadding(dp(12), dp(10), dp(12), dp(10));
        status.setBackgroundColor(PANEL2);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(14);
        page.addView(status, sp);
        setContentView(root);
    }

    private void loadProfileAvatar(ImageView avatar) {
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setBackgroundTintList(android.content.res.ColorStateList.valueOf(PANEL2));
        String photo = profilePrefs == null ? "" : profilePrefs.getString("photo_uri", "");
        if (photo != null && !photo.isEmpty()) {
            try {
                avatar.setImageURI(Uri.parse(photo));
                if (avatar.getDrawable() != null) return;
            } catch (Exception ignored) { }
        }
        try (InputStream image = getAssets().open("profile.webp")) {
            avatar.setImageBitmap(BitmapFactory.decodeStream(image));
        } catch (Exception ignored) {
            avatar.setImageResource(android.R.drawable.sym_def_app_icon);
        }
    }

    private void addNavigation(FrameLayout root) {
        LinearLayout drawer = new LinearLayout(this);
        drawer.setTag("atan_navigation_drawer");
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setPadding(dp(16), dp(24), dp(16), dp(20));
        drawer.setBackgroundColor(PANEL);
        drawer.setElevation(dp(16));
        drawer.setVisibility(View.GONE);

        ImageView avatar = new ImageView(this);
        loadProfileAvatar(avatar);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(88), dp(88));
        ap.gravity = Gravity.RIGHT;
        ap.bottomMargin = dp(10);
        drawer.addView(avatar, ap);

        // Keep owner identity and session details out of the ordinary app navigation.
        TextView appLabel = text("ATAN OS", 18, WHITE);
        appLabel.setTypeface(null, Typeface.BOLD);
        appLabel.setGravity(Gravity.CENTER);
        drawer.addView(appLabel);
        TextView state = text("واجهة التطبيق", 12, ACCENT);
        state.setGravity(Gravity.CENTER);
        state.setPadding(0, dp(4), 0, dp(16));
        drawer.addView(state);

        addDrawerButton(drawer, "ملفي الشخصي", this::showProfile);
        addDrawerButton(drawer, "إعدادات التطبيق", this::showSettings);
        addDrawerButton(drawer, "التخزين والملفات", this::showStorage);
        addDrawerButton(drawer, "حول النظام", this::showAbout);
        addDrawerButton(drawer, "الاتصال بخادم ATAN", this::showServer);
        addDrawerButton(drawer, "إغلاق القائمة", () -> drawer.setVisibility(View.GONE));

        FrameLayout.LayoutParams dpLayout = new FrameLayout.LayoutParams(dp(280), -1, Gravity.TOP | Gravity.RIGHT);
        root.addView(drawer, dpLayout);
    }

    private void addDrawerButton(LinearLayout drawer, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        button.setTextColor(WHITE);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(PANEL2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
        lp.topMargin = dp(5);
        drawer.addView(button, lp);
        button.setOnClickListener(v -> {
            drawer.setVisibility(View.GONE);
            action.run();
        });
    }

    private void addCard(String title, String body) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(15), dp(12), dp(15), dp(13)); card.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.topMargin = dp(9); page.addView(card, cp);
        TextView h = text(title, 17, WHITE); h.setTypeface(null, Typeface.BOLD); card.addView(h);
        TextView b = text(body, 14, MUTED); b.setPadding(0, dp(7), 0, 0); card.addView(b);
    }

    private void addAction(String label, Runnable action) {
        Button b = new Button(this); b.setText(label); b.setTextSize(14); b.setAllCaps(false);
        b.setTextColor(0xFF07131D);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(50));
        lp.topMargin = dp(9); page.addView(b, lp); b.setOnClickListener(v -> action.run());
    }

    private void showCreateProfile() {
        showProfileEditor(false);
    }

    private void showProfile() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        startPage("ملفي الشخصي", "ملف المستخدم المحلي في ATAN OS — مستقل عن حساب الملك");
        String name = profilePrefs.getString("display_name", "");
        String bio = profilePrefs.getString("bio", "");
        ImageView avatar = new ImageView(this);
        loadProfileAvatar(avatar);
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(dp(104), dp(104));
        imageParams.gravity = Gravity.CENTER_HORIZONTAL;
        imageParams.topMargin = dp(12);
        page.addView(avatar, imageParams);
        addCard("الاسم المعروض", name);
        addCard("نبذة", bio.isEmpty() ? "لم تُضف نبذة بعد." : bio);
        addCard("فصل الهوية", "هذا الملف محفوظ محلياً ولا ينشئ حساب ملك أو يغيّر تسجيل الدخول أو صلاحيات الخادم.");
        addAction("تعديل الملف الشخصي", () -> showProfileEditor(true));
        status.setText("تم تحميل الملف الشخصي المحفوظ على هذا الجهاز.");
    }

    private void showProfileEditor(boolean editing) {
        startPage(editing ? "تعديل الملف الشخصي" : "إنشاء ملفك الشخصي",
                "هذه الخطوة مستقلة عن إنشاء حساب الملك أو تسجيل الدخول إلى الخادم.");
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("الاسم المعروض (مطلوب)");
        name.setText(profilePrefs.getString("display_name", ""));
        EditText bio = new EditText(this);
        bio.setHint("نبذة قصيرة (اختيارية)");
        bio.setMinLines(2);
        bio.setText(profilePrefs.getString("bio", ""));
        page.addView(name, new LinearLayout.LayoutParams(-1, -2));
        page.addView(bio, new LinearLayout.LayoutParams(-1, -2));
        addAction("اختيار صورة شخصية (اختياري)", () -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("image/*");
            picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try { startActivityForResult(picker, PROFILE_PHOTO_REQUEST); }
            catch (Exception error) { status.setText("تعذر فتح منتقي الصور: " + error.getMessage()); }
        });
        addAction("حفظ الملف الشخصي", () -> {
            String displayName = name.getText().toString().trim();
            String description = bio.getText().toString().trim();
            if (displayName.isEmpty() || displayName.length() > 48) {
                status.setText("أدخل اسماً معروضاً من 1 إلى 48 حرفاً.");
                return;
            }
            SharedPreferences.Editor edit = profilePrefs.edit()
                    .putString("display_name", displayName)
                    .putString("bio", description)
                    .putBoolean("profile_created", true);
            if (pendingProfilePhotoUri != null) edit.putString("photo_uri", pendingProfilePhotoUri.toString());
            edit.apply();
            pendingProfilePhotoUri = null;
            status.setText("تم حفظ الملف الشخصي محلياً.");
            if (editing) showProfile(); else showHome();
        });
        if (editing) addAction("إلغاء التعديل", this::showProfile);
        status.setText(editing ? "عدّل بيانات الملف الشخصي ثم احفظها." : "أنشئ ملفك الشخصي أولاً. لا يلزم حساب أو كلمة مرور لهذه الخطوة.");
    }

    private void showCreateOwner() {
        AtanService.start(this);
        startPage("إعداد حساب ATAN OS", "أنشئ حساب المالك الأول على خادم الهاتف المحلي");
        addCard("حساب الملك", "أنشئ حساب المالك مرة واحدة بكلمة مرور قوية، ثم أكد هويتك ببصمة Android. لا يمكن إنشاء مالك ثانٍ بعد تهيئة الأول.");
        addCard("الخصوصية والصلاحيات", "خادم الحسابات الداخلي يبقى على loopback، وتصل إليه التطبيقات والأجهزة عبر بوابة HTTPS المشفرة مع التحقق من شهادة ATAN وصلاحيات الحساب.");
        addAction("إنشاء حساب الملك الأول", this::promptCreateOwnerAccount);
        status.setText("لا يوجد حساب ملك في قاعدة البيانات. أنشئ الحساب الأول للبدء.");
    }

    private void promptCreateOwnerAccount() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText username = new EditText(this);
        username.setSingleLine(true);
        username.setHint("اسم حساب الملك");
        EditText display = new EditText(this);
        display.setSingleLine(true);
        display.setHint("اسم العرض (اختياري)");
        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("كلمة مرور قوية — 12 محرفاً على الأقل");
        form.addView(username);
        form.addView(display);
        form.addView(password);
        new AlertDialog.Builder(this).setTitle("إنشاء حساب الملك")
            .setMessage("سيُنشأ حساب مالك واحد داخل قاعدة بيانات ATAN المحلية.")
            .setView(form)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إنشاء والتحقق بالبصمة", (dialog, which) -> {
                String user = username.getText().toString().trim();
                String name = display.getText().toString().trim();
                String pass = password.getText().toString();
                if (user.isEmpty() || user.length() > 32 || pass.length() < 12) {
                    if (status != null) status.setText("أدخل اسماً صالحاً وكلمة مرور من 12 محرفاً على الأقل.");
                    return;
                }
                String bootstrapKey = getSharedPreferences("atan_runtime_security", MODE_PRIVATE)
                    .getString("api_token_secret", "");
                if (bootstrapKey.length() < 40) {
                    status.setText("مفتاح تهيئة الخادم غير جاهز. أعد تشغيل خدمة ATAN ثم حاول.");
                    return;
                }
                status.setText("جارٍ إنشاء حساب الملك على الخادم المحلي…");
                new Thread(() -> {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("bootstrap_key", bootstrapKey);
                        body.put("username", user);
                        body.put("display_name", name.isEmpty() ? "مالك ATAN" : name);
                        body.put("password", pass);
                        JSONObject result = atanApiRequest("https://127.0.0.1:18765",
                            "POST", "/api/v1/bootstrap-owner", null, body);
                        JSONObject account = result.getJSONObject("user");
                        atanServerBaseUrl = "https://127.0.0.1:18765";
                        atanServerToken = result.getString("token");
                        atanServerRole = account.optString("role");
                        atanServerUsername = account.optString("username");
                        startPresenceHeartbeat();
                        runOnUiThread(() -> {
                            if (!"owner".equals(atanServerRole)) {
                                status.setText("رفض الخادم إنشاء دور المالك؛ لم تُمنح أي صلاحيات.");
                                return;
                            }
                            status.setText("تم إنشاء حساب الخادم. أكّد الآن بصمتك لتفعيل جلسة الملك.");
                            authenticateOwner(true);
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (status != null) status.setText("تعذر إنشاء حساب الملك: " + error.getMessage());
                        });
                    }
                }, "atan-owner-bootstrap").start();
            }).show();
    }

    private void openAtanLogin() {
        ownerSession = false;
        guestSession = true;
        guestPreview = false;
        showServer();
    }

    private void showLocked() {
        guestPreview = false;
        ownerSession = false;
        guestSession = false;
        startPage("تسجيل الدخول", "أدخل حساب ATAN لتحديد صلاحياتك");
        addCard("حساب ATAN", "سجّل الدخول بحسابك. إذا كانت قاعدة الخادم على هذا الهاتف جديدة ولا يوجد مالك، استخدم إعداد حساب الملك الأول.");
        addAction("تسجيل الدخول", this::openAtanLogin);
        status.setText("يوجد حساب في قاعدة البيانات. سجّل الدخول بالحساب المسجل.");
    }

    private void authenticateOwner(boolean creating) {
        BiometricManager manager = BiometricManager.from(this);
        if (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_SUCCESS) {
            status.setText("المصادقة الحيوية القوية غير جاهزة. تحقق من إعداد البصمة في Android.");
            return;
        }
        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    super.onAuthenticationSucceeded(result);
                    if (!"owner".equals(atanServerRole) || atanServerToken == null) {
                        if (status != null) status.setText("لم تُفتح صلاحيات الملك: جلسة الخادم غير موثقة.");
                        return;
                    }
                    try {
                        SecureSessionStore.save(MainActivity.this, atanServerToken,
                                atanServerBaseUrl, atanServerUsername);
                    } catch (Exception storageError) {
                        if (status != null) status.setText("تم التحقق من الملك، لكن تعذر حفظ الجلسة الآمنة: " +
                                storageError.getMessage());
                        return;
                    }
                    if (creating) ownerPrefs.edit().putBoolean("owner_created", true)
                            .putString("owner_name", atanServerUsername == null ? "الملك" : atanServerUsername)
                            .putBoolean("atan_service_auto_start", true).apply();
                    if (ownerPrefs.getBoolean("atan_service_auto_start", true)) AtanService.start(MainActivity.this);
                    ownerSession = true; guestSession = false; guestPreview = false; showHome();
                }
                @Override public void onAuthenticationError(int code, CharSequence message) {
                    super.onAuthenticationError(code, message);
                    if (status != null) status.setText("لم يكتمل التحقق: " + message);
                }
                @Override public void onAuthenticationFailed() {
                    super.onAuthenticationFailed();
                    if (status != null) status.setText("لم يتم التعرف على البصمة. حاول مجدداً.");
                }
            });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
            .setTitle(creating ? "إنشاء حساب الملك" : "فتح حساب الملك")
            .setSubtitle("تحقق بالبصمة المسجلة على هذا الهاتف")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("إلغاء").build();
        prompt.authenticate(info);
    }

    private void showHome() {
        // ATAN SO is the ordinary user shell; owner authentication belongs to King Control.
        ownerSession = false;
        guestSession = true;
        guestPreview = false;
        // The primary ATAN OS app is the ordinary user-facing shell.
        // Owner-only diagnostics and management stay in the separate King Control app.
        startPage("ATAN OS", "الواجهة الرئيسية للنظام");
        addCard("حالة النظام", "تطبيق ATAN OS يعمل كمضيف Android حالياً. بيئة ARM64 الافتراضية تُدار من مركز الملك المنفصل.");
        addCard("الخدمات العامة", "يمكن للمستخدم الوصول إلى إعدادات التطبيق والتخزين والملفات ومعلومات النظام والاتصال بخادم ATAN.");
        addCard("الملف الشخصي", profilePrefs.getString("display_name", "مستخدم ATAN"));
        addAction("عرض الملف الشخصي", this::showProfile);
        addCard("الخصوصية والصلاحيات", "لا تظهر هنا بيانات حساب المالك أو سجلات المستخدمين أو أدوات الإدارة. صلاحيات الإدارة محصورة في مركز تحكم الملك.");
        addAction("معاينة واجهة المستخدم العادي", this::showGuestHome);
        addAction("تحديث معلومات النظام العامة", this::showHome);
        status.setText("واجهة ATAN OS العادية جاهزة. أدوات الملك موجودة في التطبيق المنفصل فقط.");
    }


    private boolean requireOwnerServerSession() {
        if (!ownerSession) { showLocked(); return false; }
        if (atanServerToken == null || !"owner".equals(atanServerRole)) {
            status.setText("يلزم أولاً ربط حساب الملك على الخادم من صفحة خادم ATAN. البصمة وحدها تفتح التطبيق ولا تمنح صلاحية الخادم.");
            return false;
        }
        return true;
    }

    private void showControl() {
        if (!ownerSession) { showLocked(); return; }
        startPage("مركز تحكم الملك", "تشغيل نواة ATAN OS في بيئة ARM64 افتراضية معزولة");
        android.content.SharedPreferences runtimePrefs = getSharedPreferences("atan_runtime", MODE_PRIVATE);
        boolean serviceRunning = runtimePrefs.getBoolean("service_running", false);
        String serviceState = runtimePrefs.getString("service_state", "لم تُسجل حالة الخدمة بعد.");
        String apiState = runtimePrefs.getString("api_state", "لم تُسجل حالة الخادم المحلي بعد.");
        String kernelState = runtimePrefs.getString("kernel_state", "لم يتم طلب تشغيل النواة بعد.");
        addCard("حالة ATAN Service", (serviceRunning ? "عملية الخدمة نشطة. " : "عملية الخدمة غير نشطة. ") + serviceState);
        addCard("حالة خادم الحسابات المحلي", apiState);
        addCard("حالة محرك QEMU", kernelState);
        addCard("بيئة التشغيل", "QEMU system emulation • ARM64 virt • معالج افتراضي واحد • ذاكرة ضيف 256 MiB • خرج النواة عبر Serial. لا يتم استبدال Android ولا استخدام صلاحيات الجذر.");
        addCard("حدود هذه المرحلة", "هذه بيئة افتراضية أولية بلا شبكة ضيف أو واجهة رسومية أو تخزين دائم للضيف. نجاح تشغيلها لا يعني أن النواة تعمل مباشرة على عتاد الهاتف.");
        addAction("تشغيل نواة ATAN OS", this::startAtanKernel);
        addAction("إيقاف محرك QEMU", this::stopAtanKernel);
        addAction("تحديث حالة المحرك", this::showControl);
        TextView output = text("", 12, MUTED);
        output.setGravity(Gravity.TOP | Gravity.LEFT);
        output.setPadding(dp(12), dp(12), dp(12), dp(12));
        output.setBackgroundColor(PANEL);
        String savedLog = getSharedPreferences("atan_runtime", MODE_PRIVATE).getString("kernel_log", "");
        output.setText(savedLog.isEmpty() ? "مخرجات النواة ستظهر هنا بعد التشغيل." : savedLog);
        output.setMaxLines(32);
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(-1, -2);
        logParams.topMargin = dp(12);
        page.addView(output, logParams);
        kernelOutputView = output;
        status.setText(serviceRunning ? "خدمة ATAN نشطة. يمكنك تشغيل النواة أو إدارة حالة الخدمة." : "الخدمة متوقفة؛ أعد تشغيلها من التطبيق.");
    }

    private void startAtanKernel() {
        if (!requireOwnerServerSession()) return;
        getSharedPreferences("atan_owner_account", MODE_PRIVATE).edit()
            .putBoolean("atan_service_auto_start", true).apply();
        AtanService.startKernel(this, atanServerToken);
        status.setText("تم إرسال طلب تشغيل نواة ATAN. راقب الإشعار وحالة QEMU.");
    }

    private void stopAtanKernel() {
        if (!requireOwnerServerSession()) return;
        AtanService.stopKernel(this, atanServerToken);
        status.setText("تم إرسال طلب إيقاف محرك QEMU فقط؛ ستبقى خدمة ATAN Server والحسابات عاملة.");
    }

    private void saveResourceProfile(String profile) {
        if (!ownerSession) { showLocked(); return; }
        if ("أداء أعلى".equals(profile) && Build.VERSION.SDK_INT < 31) {
            status.setText("هذا التفضيل غير متاح على Android الأقدم من 12. لم يتم تغيير موارد الهاتف.");
            return;
        }
        ownerPrefs.edit().putString("resource_profile", profile).apply();
        status.setText("حُفظ التفضيل: " + profile + ". لن يتغير أداء الهاتف قبل تنفيذ محرك النظام.");
    }

    private void showSystem() {
        if (!ownerSession) { showLocked(); return; }
        startPage("مكونات ATAN OS", "تفصيل ما تم بناؤه وما لم يكتمل بعد");
        addCard("1 — نواة ARM64 ومحرك QEMU", "الحالة المستهدفة: تضمين محرك QEMU Android ARM64 داخل APK وتشغيل ملف ELF على منصة virt. هذا إقلاع افتراضي داخل التطبيق وليس إقلاعاً مباشراً على هاتف Samsung.");
        addCard("2 — نقطة الإقلاع", "ملف boot.S يهيئ مكدس النواة، يصفّر قسم BSS، ويثبت عنوان جدول الاستثناءات VBAR_EL1 قبل استدعاء atan_kernel_main.");
        addCard("3 — جدول الاستثناءات", "يوجد جدول AArch64 يحوي 16 مدخلاً، بحجم 128 بايت لكل مدخل، مع حفظ سجلات المعالج العامة قبل استدعاء معالج الاستثناء.");
        addCard("4 — معالج الاستثناءات", "يقرأ ESR_EL1 وELR_EL1 وFAR_EL1 ويطبع بيانات الاستثناء عبر PL011 UART في بيئة QEMU.");
        addCard("5 — إدارة الذاكرة", "الموجود حالياً مخصص ذاكرة مبكر من نوع bump allocator مع محاذاة وفحص حدود الذاكرة. ليس مدير ذاكرة افتراضية أو MMU كاملاً.");
        addCard("6 — تعريفات الأجهزة", "المتاح حالياً تعريف إخراج PL011 UART لمنصة QEMU virt فقط. لا توجد بعد تعريفات شاشة أو لمس أو Wi-Fi أو مودم Samsung.");
        addCard("7 — واجهة الهاتف", "واجهة Android الحالية هي لوحة مرافق منفصلة. لم يتم بعد ربط واجهة العرض بنواة تعمل داخل محاكي ARM64.");
        addCard("8 — نظام الملفات والتطبيقات", "لم يُنفذ بعد نظام ملفات للنواة أو مدير تطبيقات يشغّل برامج ATAN الأصلية.");
        addCard("9 — الشبكات والحماية", "الاتصال الحالي تستخدمه واجهة Android للوصول إلى الإنترنت. لم تنفذ بعد مكدس شبكة داخل النواة أو نظام حماية وصلاحيات للنواة.");
        addCard("10 — التحديثات", "التطبيق الحالي لا يملك بعد آلية OTA متكاملة لتحديث نواة تعمل فعلياً. يلزم تصميم تحقق من التوقيع وسلامة الإصدار قبل اعتماد التحديث.");
        addCard("ملف النواة المضمّن", kernelImageStatus());
        status.setText("هذه قائمة حالة هندسية صريحة؛ لا تعرض المكونات غير المنفذة على أنها جاهزة.");
    }

    private void showProtection() {
        if (!ownerSession) { showLocked(); return; }
        startPage("مركز الحماية", "فحوصات التطبيق والاتصال ومؤشرات الخطر");
        addCard("فحص سلامة التطبيق", "توقيع APK SHA-256:\n" + signingFingerprint());
        addCard("الصلاحيات", permissionStatus("android.permission.INTERNET") + "\n" + permissionStatus("android.permission.ACCESS_NETWORK_STATE") + "\n" + permissionStatus("android.permission.USE_BIOMETRIC"));
        addCard("فحص مؤشرات الهجوم", "لا توجد أداة فحص شاملة للهاتف داخل هذا التطبيق. يمكنه مراجعة إعداداته وملفاته واتصاله فقط؛ لا يستطيع إثبات عدم وقوع هجوم على Android.");
        addCard("مخاطر الهاتف", "هذا الفحص لا يقرأ التطبيقات الأخرى أو الملفات الخاصة بها. استخدم Google Play Protect وفحص Android المدمج لأي فحص أوسع.");
        addCard("الاشتباه بسرقة الهاتف", "لا يمكن للتطبيق تحديد السرقة أو إثبات ملكية الهاتف. يمكنه قفل واجهته المحلية فقط، ولا يستطيع تعقب الهاتف أو مسح بيانات Android.");
        addCard("بلاغات الحماية", ownerPrefs.getString("security_reports", "").isEmpty() ? "لا توجد بلاغات محلية." : ownerPrefs.getString("security_reports", ""));
        addAction("تشغيل الفحص المحلي", this::runLocalProtectionCheck);
        addAction("عرض البلاغات والطلبات", this::showRequests);
        addAction("الإبلاغ عن اشتباه بفقدان الهاتف", this::reportPossibleTheft);
        addAction("قفل حساب الملك", this::showLocked);
        status.setText("الفحص محدود بموارد التطبيق ولا يمثل شهادة خلو الهاتف من الهجمات.");
    }

    private void runLocalProtectionCheck() {
        String result = "نتيجة الفحص المحلي:\n• توقيع التطبيق: " + (signingFingerprint().startsWith("تعذر") ? "تعذر قراءته" : "تمت قراءته") +
            "\n• ملف النواة: " + (kernelImageStatus().startsWith("موجودة") ? "موجود داخل APK" : "غير موجود") +
            "\n• اتصال الشبكة: " + networkName() +
            "\n• فحص التطبيقات الأخرى والهجمات على النظام: غير متاح للتطبيق.";
        status.setText(result);
    }


    /** HTTPS-only browser: invalid certificates and all cleartext URLs are rejected. */
    private void showBrowser() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        if (browserView != null) { browserView.stopLoading(); browserView.destroy(); browserView = null; }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(8), dp(10), dp(8));
        root.setBackgroundColor(BG);
        TextView title = text("متصفح ATAN الآمن", 20, ACCENT);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(44)));
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        browserAddress = new EditText(this);
        browserAddress.setSingleLine(true);
        browserAddress.setTextSize(14);
        browserAddress.setHint("أدخل موقع HTTPS أو عبارة بحث");
        browserAddress.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        controls.addView(browserAddress, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button go = new Button(this); go.setText("اذهب"); go.setAllCaps(false);
        controls.addView(go, new LinearLayout.LayoutParams(dp(72), dp(48)));
        root.addView(controls);
        LinearLayout nav = new LinearLayout(this); nav.setOrientation(LinearLayout.HORIZONTAL);
        Button back = new Button(this); back.setText("رجوع"); back.setAllCaps(false);
        Button forward = new Button(this); forward.setText("تقدم"); forward.setAllCaps(false);
        Button home = new Button(this); home.setText("الرئيسية"); home.setAllCaps(false);
        Button exit = new Button(this); exit.setText("النظام"); exit.setAllCaps(false);
        nav.addView(back, new LinearLayout.LayoutParams(0, dp(44), 1));
        nav.addView(forward, new LinearLayout.LayoutParams(0, dp(44), 1));
        nav.addView(home, new LinearLayout.LayoutParams(0, dp(44), 1));
        nav.addView(exit, new LinearLayout.LayoutParams(0, dp(44), 1));
        root.addView(nav);
        root.addView(text("HTTPS فقط • التحقق من الشهادات مفعّل • لا نتجاوز تحذيرات TLS", 12, ACCENT),
                new LinearLayout.LayoutParams(-1, dp(34)));
        browserView = new WebView(this);
        browserView.getSettings().setJavaScriptEnabled(true);
        browserView.getSettings().setDomStorageEnabled(true);
        browserView.getSettings().setAllowFileAccess(false);
        browserView.getSettings().setAllowContentAccess(false);
        browserView.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        browserView.getSettings().setSupportMultipleWindows(false);
        if (Build.VERSION.SDK_INT >= 26) browserView.getSettings().setSafeBrowsingEnabled(true);
        browserView.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        browserView.setWebChromeClient(new WebChromeClient());
        browserView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!"https".equalsIgnoreCase(request.getUrl().getScheme())) {
                    Toast.makeText(MainActivity.this, "تم حظر الاتصال غير المشفر. استخدم HTTPS.", Toast.LENGTH_LONG).show();
                    return true;
                }
                return false;
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                if (isPinnedAtanGateway(error)) {
                    handler.proceed();
                    Toast.makeText(MainActivity.this, "تم التحقق من شهادة خادم ATAN المحلية ببصمة موثوقة.", Toast.LENGTH_SHORT).show();
                } else {
                    handler.cancel();
                    Toast.makeText(MainActivity.this, "رفض الموقع: شهادة TLS غير موثوقة أو لا تطابق العنوان.", Toast.LENGTH_LONG).show();
                }
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (browserAddress != null) browserAddress.setText(url);
            }
        });
        LinearLayout.LayoutParams webParams = new LinearLayout.LayoutParams(-1, 0, 1);
        webParams.topMargin = dp(4); root.addView(browserView, webParams);
        go.setOnClickListener(v -> navigateBrowser());
        browserAddress.setOnEditorActionListener((v, actionId, event) -> { navigateBrowser(); return true; });
        back.setOnClickListener(v -> { if (browserView != null && browserView.canGoBack()) browserView.goBack(); });
        forward.setOnClickListener(v -> { if (browserView != null && browserView.canGoForward()) browserView.goForward(); });
        home.setOnClickListener(v -> { if (browserView != null) browserView.loadUrl("https://duckduckgo.com/"); });
        exit.setOnClickListener(v -> { if (browserView != null) { browserView.stopLoading(); browserView.destroy(); browserView = null; } showHome(); });
        setContentView(root);
        browserView.loadUrl("https://duckduckgo.com/");
    }

    /** Trust the ATAN gateway only when its certificate exactly matches the
     * public certificate exposed by the same-signature King Control Center app. */
    private boolean isPinnedAtanGateway(SslError error) {
        try {
            Uri uri = Uri.parse(error.getUrl());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != 18765) return false;
            if (Build.VERSION.SDK_INT < 29) return false;
            X509Certificate expected = readPinnedAtanCertificate();
            X509Certificate presented = error.getCertificate().getX509Certificate();
            if (expected == null || presented == null) return false;
            presented.checkValidity();
            expected.checkValidity();
            byte[] expectedBytes = expected.getEncoded();
            byte[] presentedBytes = presented.getEncoded();
            return MessageDigest.isEqual(expectedBytes, presentedBytes);
        } catch (Exception e) {
            return false;
        }
    }


    private void navigateBrowser() {
        if (browserView == null || browserAddress == null) return;
        String value = browserAddress.getText().toString().trim();
        if (value.isEmpty()) return;
        String url;
        try {
            if (value.regionMatches(true, 0, "https://", 0, 8)) {
                url = value;
            } else if (value.contains("://")) {
                Toast.makeText(this, "المتصفح يمنع HTTP وأي بروتوكول غير HTTPS.", Toast.LENGTH_LONG).show();
                return;
            } else if (value.contains(" ") || !value.contains(".")) {
                url = "https://duckduckgo.com/?q=" + Uri.encode(value);
            } else {
                url = "https://" + value;
            }
            browserView.loadUrl(url);
        } catch (Exception error) { Toast.makeText(this, "عنوان الموقع غير صالح.", Toast.LENGTH_SHORT).show(); }
    }
    private void showServer() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        startPage("خادم ATAN والرسائل", "اتصال مباشر بخدمة ATAN OS API");
        EditText endpoint = new EditText(this);
        endpoint.setSingleLine(true);
        endpoint.setHint("عنوان الخادم، مثال: https://127.0.0.1:18765");
        String savedEndpoint = ownerPrefs.getString("atan_server_url", atanServerBaseUrl);
        if ("http://127.0.0.1:8765".equals(savedEndpoint) || "http://localhost:8765".equals(savedEndpoint)) {
            savedEndpoint = "https://127.0.0.1:18765";
        }
        endpoint.setText(savedEndpoint);
        EditText username = new EditText(this);
        username.setSingleLine(true);
        username.setHint("اسم حساب ATAN");
        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType( android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("كلمة مرور حساب الخادم");
        addCard("حالة الربط", atanServerToken == null
            ? "غير مسجل الدخول إلى الخادم. بصمة Android وحدها لا تمنح صلاحية خادم."
            : "الحساب: " + atanServerUsername + " — الصلاحية: " + atanServerRole + " — جلسة مؤقتة.");
        page.addView(endpoint);
        page.addView(username);
        page.addView(password);
        addAction("اتصال وتسجيل الدخول", () -> {
            String base = endpoint.getText().toString().trim().replaceAll("/+$", "");
            String host;
            try {
                URL parsed = new URL(base);
                host = parsed.getHost();
                boolean secure = "https".equalsIgnoreCase(parsed.getProtocol());
                if (!secure) {
                    status.setText("رفض الاتصال غير المشفر. خادم ATAN يقبل HTTPS فقط.");
                    return;
                }
            } catch (Exception e) { status.setText("عنوان الخادم غير صالح."); return; }
            String user = username.getText().toString().trim();
            String pass = password.getText().toString();
            if (user.isEmpty() || pass.isEmpty()) { status.setText("أدخل اسم الحساب وكلمة المرور."); return; }
            ownerPrefs.edit().putString("atan_server_url", base).apply();
            status.setText("جارٍ الاتصال بخادم ATAN…");
            new Thread(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("username", user);
                    body.put("password", pass);
                    JSONObject result = atanApiRequest(base, "POST", "/api/v1/login", null, body);
                    String token = result.getString("token");
                    JSONObject account = result.getJSONObject("user");
                    String role = account.optString("role", "");
                    if ("owner".equals(role)) {
                        runOnUiThread(() -> {
                            status.setText("هذا حساب مالك. لا يمكن فتح جلسة الإدارة من ATAN SO؛ استخدم تطبيق ATAN King Control المستقل.");
                        });
                        return;
                    }
                    if (!"user".equals(role)) {
                        throw new Exception("هذا التطبيق يقبل حسابات المستخدمين فقط؛ صلاحيات الملك محصورة في King Control.");
                    }
                    atanServerBaseUrl = base;
                    atanServerToken = token;
                    atanServerRole = "user";
                    atanServerUsername = account.optString("username");
                    startPresenceHeartbeat();
                    runOnUiThread(() -> {
                        guestPreview = false;
                        SecureSessionStore.clear(MainActivity.this);
                        ownerSession = false;
                        guestSession = true;
                        ownerPrefs.edit().putString("atan_server_url", base).apply();
                        showGuestHome();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> { if (status != null) status.setText("فشل الاتصال أو تسجيل الدخول: " + e.getMessage()); });
                }
            }).start();
        });
        addAction("فتح بوابة ATAN HTTPS في المتصفح", () -> {
            showBrowser();
            if (browserAddress != null) {
                browserAddress.setText("https://127.0.0.1:18765/health");
                navigateBrowser();
            }
        });
        addAction("فحص حالة الخادم", () -> {
            String base = endpoint.getText().toString().trim().replaceAll("/+$", "");
            new Thread(() -> {
                try {
                    JSONObject result = atanApiRequest(base, "GET", "/api/status", null, null);
                    runOnUiThread(() -> { if (status != null) status.setText("الخادم: " +
                        result.optString("system") + " — " + result.optString("status") +
                        " — API " + result.optString("api_version")); });
                } catch (Exception e) {
                    runOnUiThread(() -> { if (status != null) status.setText("تعذر الوصول إلى الخادم: " + e.getMessage()); });
                }
            }).start();
        });
        addAction("إرسال طلب إلى مركز الملك", this::promptFeatureRequest);
        addAction("عرض طلباتي المركزية", this::showRequests);
        addAction("عرض الرسائل الواردة والصادرة", () -> loadAtanMessages());
        addAction("إرسال رسالة أو رد", () -> promptAtanMessage());
        addAction("تسجيل الخروج من الخادم", () -> {
            final String token = atanServerToken;
            final String base = atanServerBaseUrl;
            if (token == null) {
                status.setText("لا توجد جلسة خادم مفتوحة.");
                return;
            }
            status.setText("جارٍ إنهاء جلسة الخادم…");
            new Thread(() -> {
                String message = "تم تسجيل الخروج محلياً.";
                try {
                    atanApiRequest(base, "POST", "/api/v1/logout", token, new JSONObject());
                    message = "تم تسجيل الخروج وإبطال رمز الجلسة على الخادم.";
                } catch (Exception e) {
                    message = "تعذر إبطال الجلسة على الخادم؛ أُغلقت الجلسة محلياً فقط. " + e.getMessage();
                }
                stopPresenceHeartbeat();
                SecureSessionStore.clear(MainActivity.this);
                atanServerToken = null;
                atanServerRole = null;
                atanServerUsername = null;
                ownerSession = false;
                guestSession = false;
                guestPreview = false;
                final String resultMessage = message;
                runOnUiThread(() -> {
                    showHome();
                    if (status != null) status.setText(resultMessage);
                });
            }).start();
        });
        status.setText("هذه الواجهة للمستخدم والاتصال بالخادم فقط. إدارة النظام والحسابات والخدمات متاحة في King Control.");
    }

    private JSONObject atanApiRequest(String base, String method, String path,
                                      String token, JSONObject body) throws Exception {
        HttpsURLConnection connection = null;
        try {
            URL target = new URL(base + path);
            if (!"https".equalsIgnoreCase(target.getProtocol())) {
                throw new SecurityException("ATAN refuses all unencrypted HTTP API requests.");
            }
            connection = (HttpsURLConnection) target.openConnection();
            if (target.getPort() == 18765) {
                connection.setSSLSocketFactory(pinnedAtanSslContext().getSocketFactory());
                // The exact Android-Keystore certificate pin authenticates this service,
                // including when a reachable public IPv6 address is used.
                connection.setHostnameVerifier((host, session) -> true);
            }
            connection.setRequestMethod(method);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "application/json");
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 400 ? connection.getInputStream() : connection.getErrorStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (stream != null) {
                try (InputStream in = stream) {
                    byte[] buffer = new byte[4096]; int count;
                    while ((count = in.read(buffer)) != -1) output.write(buffer, 0, count);
                }
            }
            String response = output.toString("UTF-8");
            JSONObject json = response.isEmpty() ? new JSONObject() : new JSONObject(response);
            if (code < 200 || code >= 300) throw new Exception(json.optString("message", json.optString("error", "HTTP " + code)));
            return json;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private X509Certificate readPinnedAtanCertificate() throws Exception {
        Uri uri = Uri.parse("content://org.atanos.controlcenter.tls/certificate");
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new SecurityException("ATAN TLS certificate provider unavailable");
            int index = cursor.getColumnIndex("certificate_der_base64");
            if (index < 0) throw new SecurityException("ATAN TLS certificate missing");
            byte[] der = Base64.decode(cursor.getString(index), Base64.DEFAULT);
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new java.io.ByteArrayInputStream(der));
        }
    }

    private javax.net.ssl.SSLContext pinnedAtanSslContext() throws Exception {
        final X509Certificate expected = readPinnedAtanCertificate();
        expected.checkValidity();
        javax.net.ssl.X509TrustManager trust = new javax.net.ssl.X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws java.security.cert.CertificateException { throw new java.security.cert.CertificateException("Client certificates are not used"); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws java.security.cert.CertificateException {
                if (chain == null || chain.length == 0) throw new java.security.cert.CertificateException("Missing ATAN server certificate");
                try {
                    chain[0].checkValidity();
                    if (!MessageDigest.isEqual(expected.getEncoded(), chain[0].getEncoded())) {
                        throw new java.security.cert.CertificateException("ATAN TLS certificate pin mismatch");
                    }
                } catch (java.security.cert.CertificateException e) { throw e; }
                catch (Exception e) { throw new java.security.cert.CertificateException("ATAN TLS verification failed", e); }
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[]{expected}; }
        };
        javax.net.ssl.SSLContext ssl = javax.net.ssl.SSLContext.getInstance("TLS");
        ssl.init(null, new javax.net.ssl.TrustManager[]{trust}, new java.security.SecureRandom());
        return ssl;
    }

    private void loadAtanMessages() {
        if (atanServerToken == null) { status.setText("سجل الدخول إلى خادم ATAN أولاً."); return; }
        status.setText("جارٍ تحميل الرسائل…");
        new Thread(() -> {
            try {
                JSONObject result = atanApiRequest(atanServerBaseUrl, "GET", "/api/v1/messages", atanServerToken, null);
                JSONArray messages = result.optJSONArray("messages");
                StringBuilder text = new StringBuilder();
                if (messages != null) for (int i = 0; i < messages.length(); i++) {
                    JSONObject m = messages.getJSONObject(i);
                    text.append("#").append(m.optLong("id")).append("  ")
                        .append(m.optString("sender")).append(" → ").append(m.optString("recipient"))
                        .append("\\n").append(m.optString("body")).append("\\n\\n");
                }
                String display = text.length() == 0 ? "لا توجد رسائل بعد." : text.toString();
                runOnUiThread(() -> {
                    if (page != null) {
                        addCard("صندوق رسائل ATAN", display);
                        if (status != null) status.setText("تم تحميل الرسائل من الخادم.");
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> { if (status != null) status.setText("تعذر تحميل الرسائل: " + e.getMessage()); });
            }
        }).start();
    }

    private void promptAtanMessage() {
        if (atanServerToken == null) { status.setText("سجل الدخول إلى خادم ATAN أولاً."); return; }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText recipient = new EditText(this);
        recipient.setSingleLine(true);
        recipient.setHint("اسم حساب المستلم");
        EditText replyId = new EditText(this);
        replyId.setSingleLine(true);
        replyId.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        replyId.setHint("رقم الرسالة للرد عليها (اختياري)");
        EditText body = new EditText(this);
        body.setHint("اكتب الرسالة أو الرد");
        body.setMinLines(3);
        form.addView(recipient);
        form.addView(replyId);
        form.addView(body);
        new AlertDialog.Builder(this).setTitle("رسالة ATAN")
            .setView(form).setNegativeButton("إلغاء", null)
            .setPositiveButton("إرسال", (dialog, which) -> {
                String to = recipient.getText().toString().trim();
                String message = body.getText().toString().trim();
                String reply = replyId.getText().toString().trim();
                if (to.isEmpty() || message.isEmpty()) { status.setText("المستلم والرسالة مطلوبان."); return; }
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("recipient", to);
                        payload.put("body", message);
                        if (!reply.isEmpty()) payload.put("reply_to", Long.parseLong(reply));
                        JSONObject result = atanApiRequest(atanServerBaseUrl, "POST", "/api/v1/messages",
                            atanServerToken, payload);
                        runOnUiThread(() -> { if (status != null) status.setText("أُرسلت الرسالة بنجاح. رقمها: " + result.optLong("message_id")); });
                    } catch (Exception e) {
                        runOnUiThread(() -> { if (status != null) status.setText("فشل إرسال الرسالة أو الرد: " + e.getMessage()); });
                    }
                }).start();
            }).show();
    }

    private void promptCreateAtanUser() {
        if (!requireOwnerServerSession()) {
            if (status != null) status.setText("إنشاء الحسابات يتطلب جلسة مالك ATAN مسجلة على الخادم.");
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText username = new EditText(this);
        username.setSingleLine(true);
        username.setHint("اسم المستخدم (بالإنجليزية)");
        EditText display = new EditText(this);
        display.setSingleLine(true);
        display.setHint("الاسم الظاهر");
        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("كلمة مرور قوية — 12 محرفاً على الأقل");
        form.addView(username);
        form.addView(display);
        form.addView(password);
        new AlertDialog.Builder(this).setTitle("إنشاء حساب ATAN")
            .setView(form).setNegativeButton("إلغاء", null)
            .setPositiveButton("إنشاء", (dialog, which) -> {
                String user = username.getText().toString().trim();
                String name = display.getText().toString().trim();
                String pass = password.getText().toString();
                if (user.isEmpty() || pass.length() < 12) {
                    if (status != null) status.setText("اسم المستخدم وكلمة مرور من 12 محرفاً على الأقل مطلوبان.");
                    return;
                }
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("username", user);
                        payload.put("display_name", name.isEmpty() ? user : name);
                        payload.put("password", pass);
                        JSONObject result = atanApiRequest(atanServerBaseUrl, "POST", "/api/v1/users",
                            atanServerToken, payload);
                        JSONObject account = result.getJSONObject("user");
                        runOnUiThread(() -> { if (status != null) status.setText("أُنشئ الحساب: " +
                            account.optString("username") + " — الصلاحية: " + account.optString("role")); });
                    } catch (Exception e) {
                        runOnUiThread(() -> { if (status != null) status.setText("فشل إنشاء الحساب: " + e.getMessage()); });
                    }
                }).start();
            }).show();
    }

    private void promptDeleteAtanAccount() {
        if (atanServerToken == null) {
            status.setText("سجّل الدخول إلى خادم ATAN أولاً.");
            return;
        }
        if (ownerSession && !guestPreview && !"owner".equals(atanServerRole)) {
            status.setText("حذف حسابات المستخدمين يتطلب جلسة المالك على الخادم.");
            return;
        }
        EditText target = new EditText(this);
        target.setSingleLine(true);
        boolean adminDelete = ownerSession && !guestPreview;
        target.setHint(adminDelete ? "اسم المستخدم المراد حذفه" : "اكتب اسم حسابك لتأكيد الحذف");
        if (!adminDelete) target.setText(atanServerUsername == null ? "" : atanServerUsername);
        new AlertDialog.Builder(this)
            .setTitle(adminDelete ? "حذف حساب مستخدم" : "حذف حسابي نهائياً")
            .setMessage(adminDelete
                ? "سيُحذف حساب المستخدم ورسائله المرتبطة به. لا يمكن التراجع عن هذا الإجراء."
                : "سيُحذف حسابك ورسائلك المرتبطة به نهائياً. حساب المالك الرئيسي محمي.")
            .setView(target)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حذف", (dialog, which) -> {
                String name = target.getText().toString().trim();
                if (name.isEmpty()) {
                    status.setText("أدخل اسم الحساب.");
                    return;
                }
                if (!adminDelete && !name.equalsIgnoreCase(atanServerUsername)) {
                    status.setText("اكتب اسم حسابك الحالي تماماً لتأكيد الحذف.");
                    return;
                }
                final String token = atanServerToken;
                final String base = atanServerBaseUrl;
                status.setText("جارٍ حذف الحساب…");
                new Thread(() -> {
                    try {
                        JSONObject result = atanApiRequest(base, "DELETE",
                            "/api/v1/users/" + Uri.encode(name), token, null);
                        boolean selfDeleted = !adminDelete;
                        if (selfDeleted) {
                            stopPresenceHeartbeat();
                            atanServerToken = null;
                            atanServerRole = null;
                            atanServerUsername = null;
                            ownerSession = false;
                            guestSession = false;
                            guestPreview = false;
                        }
                        final String message = "تم حذف الحساب: " + result.optString("username", name);
                        runOnUiThread(() -> {
                            if (selfDeleted) {
                                showLocked();
                                if (status != null) status.setText(message);
                            } else if (status != null) {
                                status.setText(message);
                            }
                        });
                    } catch (Exception e) {
                        runOnUiThread(() -> { if (status != null) status.setText("فشل حذف الحساب: " + e.getMessage()); });
                    }
                }).start();
            }).show();
    }

    private void showNetwork() {
        if (!ownerSession) { showLocked(); return; }
        startPage("الشبكة والاتصال", "حالة اتصال Android واختبار الوصول إلى المستودع");
        addCard("نوع الاتصال الحالي", networkName());
        addCard("اختبار الإنترنت", "يرسل التطبيق طلب HTTPS إلى واجهة GitHub API ويعرض رمز الاستجابة. هذا يختبر الوصول إلى GitHub وليس سرعة الإنترنت العامة.");
        addCard("خصوصية الاتصال", "لا يحتاج التطبيق إلى قراءة محتوى التصفح أو الرسائل. صلاحيات الشبكة المعلنة مقتصرة على الإنترنت ومعرفة حالة الاتصال.");
        addAction("اختبار اتصال HTTPS الآن", this::checkInternet);
        addAction("تحديث حالة الشبكة", this::showNetwork);
        status.setText("جاهز لفحص اتصال المستودع.");
    }

    private void showSettings() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        startPage("إعدادات التطبيق", "إعدادات واجهة ATAN OS على هذا الهاتف");
        android.content.SharedPreferences settings = getSharedPreferences("atan_app_settings", MODE_PRIVATE);
        String language = settings.getString("language", "ar");
        addCard("لغة الواجهة المفضلة", "اللغة المحفوظة: " + ("en".equals(language) ? "English" : "العربية"));
        addAction("العربية", () -> {
            settings.edit().putString("language", "ar").apply();
            status.setText("تم حفظ تفضيل اللغة العربية.");
            showSettings();
        });
        addAction("English", () -> {
            settings.edit().putString("language", "en").apply();
            status.setText("English preference saved. Full English translation is not yet applied to every screen.");
            showSettings();
        });
        addCard("المظهر", "واجهة التطبيق تستخدم حالياً المظهر الداكن البنفسجي المعتمد.");
        addCard("الخصوصية", "لا يحتاج التطبيق إلى صلاحيات الجذر أو الوصول إلى محتوى التطبيقات الأخرى.");
        status.setText("تم تحميل إعدادات التطبيق.");
    }

    private void showStorage() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        startPage("التخزين والملفات", "مساحة التطبيق وملف النظام ومصدر المشروع");
        addCard("المساحة المتاحة", freeStorage());
        addCard("صورة النواة", kernelImageStatus());
        addCard("ملفات المصدر", "يمكن تنزيل أرشيف مصدر ATAN OS إلى مجلد Download. هذا أرشيف شيفرة مصدر، وليس صورة تثبيت أو نظاماً قابلاً للإقلاع على الهاتف.");
        addCard("نطاق الوصول", "يعتمد التطبيق على آلية DownloadManager الرسمية في Android. لا يملك مدير ملفات كاملاً داخل النواة حتى الآن.");
        addAction("تنزيل أرشيف مصدر ATAN OS", this::downloadSource);
        addAction("تحديث معلومات التخزين", this::showStorage);
        status.setText("معلومات التخزين مأخوذة من Android.");
    }

    private void showOwner() {
        if (!ownerSession) { showLocked(); return; }
        startPage("حساب الملك", "إدارة جلسة المالك والمصادقة الحيوية");
        addCard("اسم الحساب", ownerPrefs.getString("owner_name", "الملك"));
        addCard("حالة الحساب", "تم إنشاء الحساب على هذا التطبيق: " + (ownerPrefs.getBoolean("owner_created", false) ? "نعم" : "لا"));
        addCard("آلية الدخول", "يعرض Android نافذة المصادقة الحيوية BIOMETRIC_STRONG. التطبيق لا يقرأ بيانات البصمة ولا يخزنها؛ Android هو من يتحقق منها.");
        addCard("نطاق الحساب الحالي", "يحمي التنقل داخل واجهات هذا التطبيق فقط. لم يُربط بعد بمدير مستخدمين أو صلاحيات داخل نواة ATAN OS.");
        addAction("إعادة التحقق بالبصمة", () -> authenticateOwner(false));
        addAction("قفل حساب الملك", this::showLocked);
        status.setText("جلسة المالك مفتوحة على مستوى واجهة التطبيق.");
    }

    private void showGuestHome() {
        guestPreview = ownerSession;
        if (!ownerSession) guestSession = true;
        startPage("مساحة المستخدم", "تنقل محدود — لا تتضمن صلاحيات إدارة الملك");
        addCard("حالة ATAN OS", "التطبيق المرافق يعمل. النواة ARM64 مضمّنة داخل التطبيق؛ إدارة النواة وصلاحيات النظام منفصلة عن مساحة المستخدم.");
        addCard("الصلاحيات", "يمكنك الاطلاع على الحالة العامة وإرسال طلبات إلى المطور. لا تتضمن مساحة المستخدم أدوات إدارة النظام أو صلاحيات الملك.");
        addCard("الاستخدام المسموح", "يجب استخدام النظام بطريقة قانونية وآمنة. لا يوفر التطبيق أدوات لتجاوز حماية Android أو الوصول غير المصرح به إلى أجهزة أو حسابات الآخرين.");
        addAction("ملفي الشخصي", this::showProfile);
        addAction("إرسال طلب ميزة للمطور", this::promptFeatureRequest);
        addAction("الإبلاغ عن مشكلة حماية", this::promptSecurityReport);
        addAction("الاتصال بخادم ATAN والرسائل", this::showServer);
        addAction("الإبلاغ عن اشتباه بفقدان الهاتف", this::reportPossibleTheft);
        addAction("قفل مساحة المستخدم", this::showLocked);
        status.setText(guestPreview
            ? "معاينة واجهة المستخدم — صلاحيات الملك محفوظة، ولا تظهر أدوات الإدارة في هذه الشاشة."
            : "واجهة المستخدم الواحدة نشطة. لا توجد قائمة تنقل أو وصول إلى أقسام الملك.");
    }

    private void showRequests() {
        if (atanServerToken == null) {
            status.setText("اتصل بخادم ATAN بحسابك أولاً لعرض طلباتك المركزية.");
            return;
        }
        startPage("طلباتي إلى مركز الملك", "طلبات محفوظة على خادم ATAN المركزي");
        addCard("الخصوصية", "يمكنك رؤية طلبات حسابك فقط. لا يمكن للمستخدم العادي رؤية طلبات الآخرين.");
        status.setText("جارٍ تحميل طلباتك من الخادم...");
        new Thread(() -> {
            try {
                JSONObject result = atanApiRequest(atanServerBaseUrl, "GET", "/api/v1/requests",
                        atanServerToken, null);
                JSONArray requests = result.optJSONArray("requests");
                StringBuilder report = new StringBuilder();
                if (requests != null) for (int i = 0; i < requests.length(); i++) {
                    JSONObject item = requests.getJSONObject(i);
                    report.append("#").append(item.optLong("id")).append(" — ")
                            .append(item.optString("title")).append("\n")
                            .append("الحالة: ").append(item.optString("status")).append("\n")
                            .append(item.optString("owner_note")).append("\n\n");
                }
                String output = report.length() == 0 ? "لا توجد طلبات مرسلة من حسابك." : report.toString();
                runOnUiThread(() -> {
                    addCard("الطلبات المركزية", output);
                    status.setText("تم تحميل الطلبات من ATAN Server.");
                });
            } catch (Exception e) {
                runOnUiThread(() -> status.setText("تعذر تحميل الطلبات: " + e.getMessage()));
            }
        }, "atan-user-requests").start();
    }

    private void promptFeatureRequest() {
        if (atanServerToken == null) {
            status.setText("اتصل بخادم ATAN بحسابك أولاً حتى يصل الطلب إلى مركز الملك.");
            return;
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText title = new EditText(this);
        title.setSingleLine(true);
        title.setHint("عنوان الطلب");
        EditText body = new EditText(this);
        body.setHint("اشرح طلبك لمركز الملك");
        body.setMinLines(3);
        form.addView(title);
        form.addView(body);
        new AlertDialog.Builder(this).setTitle("إرسال طلب إلى مركز الملك")
            .setView(form).setNegativeButton("إلغاء", null)
            .setPositiveButton("إرسال", (d, w) -> {
                String requestTitle = title.getText().toString().trim();
                String requestBody = body.getText().toString().trim();
                if (requestTitle.isEmpty() || requestBody.isEmpty()) {
                    status.setText("عنوان الطلب ومحتواه مطلوبان.");
                    return;
                }
                status.setText("جارٍ إرسال الطلب إلى مركز ATAN...");
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("title", requestTitle);
                        payload.put("category", "user");
                        payload.put("body", requestBody);
                        JSONObject result = atanApiRequest(atanServerBaseUrl, "POST",
                                "/api/v1/requests", atanServerToken, payload);
                        runOnUiThread(() -> status.setText("وصل طلبك إلى مركز الملك. رقم الطلب: "
                                + result.optLong("request_id")));
                    } catch (Exception e) {
                        runOnUiThread(() -> status.setText("تعذر إرسال الطلب: " + e.getMessage()));
                    }
                }, "atan-submit-user-request").start();
            }).show();
    }

    private void promptSecurityReport() {
        if (atanServerToken == null) {
            status.setText("اتصل بخادم ATAN أولاً حتى يصل البلاغ إلى مركز الملك.");
            return;
        }
        EditText input = new EditText(this);
        input.setHint("صف المشكلة دون إدخال كلمات مرور أو بيانات خاصة");
        input.setMinLines(3);
        new AlertDialog.Builder(this)
            .setTitle("إرسال بلاغ إلى مركز الملك")
            .setView(input)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إرسال", (d, w) -> {
                String value = input.getText().toString().trim();
                if (value.isEmpty()) { status.setText("لا يمكن إرسال بلاغ فارغ."); return; }
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("title", "بلاغ حماية من المستخدم");
                        payload.put("category", "security");
                        payload.put("body", value);
                        JSONObject result = atanApiRequest(atanServerBaseUrl, "POST",
                                "/api/v1/requests", atanServerToken, payload);
                        runOnUiThread(() -> status.setText("وصل البلاغ إلى مركز الملك. رقم الطلب: "
                                + result.optLong("request_id")));
                    } catch (Exception e) {
                        runOnUiThread(() -> status.setText("تعذر إرسال البلاغ: " + e.getMessage()));
                    }
                }, "atan-submit-security-report").start();
            }).show();
    }

    private void reportPossibleTheft() {
        new AlertDialog.Builder(this)
            .setTitle("اشتباه بفقدان الهاتف")
            .setMessage("يمكن للتطبيق قفل واجهته المحلية فقط. لا يستطيع تحديد موقع الهاتف أو إثبات السرقة أو قفل Android أو مسح بياناته عن بُعد.")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("قفل التطبيق الآن", (d, w) -> showLocked())
            .show();
    }

    private void showAbout() {
        if (!ownerSession && !guestSession) { showLocked(); return; }
        startPage("حول ATAN OS", "معلومات النظام والتطبيق والهاتف الحالي");
        addCard("اسم النظام", "ATAN OS — نظام ARM64 قيد التطوير ويعمل حالياً داخل تطبيق Android مضيف.");
        addCard("إصدار تطبيق ATAN OS", appVersion());
        addCard("نظام الهاتف الحالي", "Android " + Build.VERSION.RELEASE + " • API " + Build.VERSION.SDK_INT);
        addCard("جهاز الهاتف الحالي", Build.MANUFACTURER + " " + Build.MODEL);
        addCard("هدف هذه النسخة", "توفير واجهة عربية منظمة لمتابعة حالة النواة ومعلومات الهاتف والشبكة والتخزين، مع بوابة حساب الملك.");
        addCard("التمييز بين النظام والتطبيق", "ATAN OS هو مشروع النواة والنظام. تطبيق Android هو الواجهة المضيفة الحالية. نجاح بناء APK لا يعني أن النواة أقلعت على الهاتف.");
        addCard("المنصة المختبرة", "بناء ARM64 واختبار إقلاع النواة في QEMU virt. لم يتم إثبات الإقلاع على عتاد هاتف حقيقي.");
        status.setText("تعرض هذه الصفحة معلومات النظام والتطبيق وإصدار Android والجهاز الحالي.");
    }

    /** Fetch the latest published GitHub Release, verify its asset digest, then hand off to Android. */
    private void checkForAtanOta() {
        if (!ownerSession) { showLocked(); return; }
        status.setText("جارٍ التحقق من أحدث إصدار منشور على GitHub…");
        new Thread(() -> {
            java.io.File staged = null;
            try {
                URL api = new URL(REPO_API + "/releases?per_page=100");
                HttpURLConnection connection = (HttpURLConnection) api.openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(20000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "ATAN-OS-Android-Updater");
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                try {
                    int code = connection.getResponseCode();
                    if (code != 200) throw new java.io.IOException("GitHub Releases HTTP " + code);
                    ByteArrayOutputStream jsonBytes = new ByteArrayOutputStream();
                    try (InputStream in = connection.getInputStream()) {
                        byte[] buffer = new byte[8192]; int count;
                        while ((count = in.read(buffer)) != -1) {
                            if (jsonBytes.size() + count > 1024 * 1024) throw new java.io.IOException("بيانات الإصدار كبيرة بصورة غير متوقعة.");
                            jsonBytes.write(buffer, 0, count);
                        }
                    }
                    JSONArray releases = new JSONArray(jsonBytes.toString("UTF-8"));
                    JSONObject release = null;
                    // This repository also contains legacy ATAN DONE releases. Only
                    // consider stable tags explicitly namespaced for ATAN OS.
                    for (int releaseIndex = 0; releaseIndex < releases.length(); releaseIndex++) {
                        JSONObject candidateRelease = releases.getJSONObject(releaseIndex);
                        String tag = candidateRelease.optString("tag_name", "");
                        if (tag.startsWith("atan-os-")
                                && !candidateRelease.optBoolean("draft", true)
                                && !candidateRelease.optBoolean("prerelease", true)) {
                            release = candidateRelease;
                            break;
                        }
                    }
                    if (release == null) throw new java.io.IOException("لا يوجد إصدار ATAN OS مستقر منشور بعد.");
                    JSONArray assets = release.optJSONArray("assets");
                    JSONObject apkAsset = null;
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject asset = assets.getJSONObject(i);
                            if ("app-release.apk".equals(asset.optString("name"))) { apkAsset = asset; break; }
                        }
                    }
                    if (apkAsset == null) throw new java.io.IOException("لم يُرفق app-release.apk بهذا الإصدار.");
                    String digest = apkAsset.optString("digest", "");
                    if (!digest.matches("sha256:[0-9a-fA-F]{64}")) {
                        throw new SecurityException("الإصدار لا يحتوي بصمة SHA-256 موثوقة من GitHub.");
                    }
                    long expectedSize = apkAsset.optLong("size", -1);
                    if (expectedSize <= 0 || expectedSize > 300L * 1024L * 1024L) {
                        throw new SecurityException("حجم حزمة التحديث غير مقبول.");
                    }
                    String downloadUrl = apkAsset.getString("browser_download_url");
                    java.io.File otaDir = new java.io.File(getFilesDir(), "ota");
                    if (!otaDir.exists() && !otaDir.mkdirs()) throw new java.io.IOException("تعذر إنشاء مساحة التحديث الداخلية.");
                    staged = new java.io.File(otaDir, "atan-os-release.apk");
                    HttpURLConnection download = (HttpURLConnection) new URL(downloadUrl).openConnection();
                    download.setConnectTimeout(20000);
                    download.setReadTimeout(30000);
                    download.setInstanceFollowRedirects(true);
                    download.setRequestProperty("User-Agent", "ATAN-OS-Android-Updater");
                    try {
                        int downloadCode = download.getResponseCode();
                        if (downloadCode != 200) throw new java.io.IOException("تعذر تنزيل الحزمة: HTTP " + downloadCode);
                        MessageDigest sha = MessageDigest.getInstance("SHA-256");
                        long total = 0;
                        try (InputStream in = download.getInputStream();
                             java.io.FileOutputStream out = new java.io.FileOutputStream(staged, false)) {
                            byte[] buffer = new byte[16384]; int count;
                            while ((count = in.read(buffer)) != -1) {
                                total += count;
                                if (total > expectedSize || total > 300L * 1024L * 1024L) throw new java.io.IOException("تجاوز التنزيل الحجم المعلن.");
                                sha.update(buffer, 0, count);
                                out.write(buffer, 0, count);
                            }
                            out.getFD().sync();
                        }
                        if (total != expectedSize) throw new SecurityException("حجم الملف لا يطابق بيانات الإصدار.");
                        StringBuilder actual = new StringBuilder();
                        for (byte b : sha.digest()) actual.append(String.format(Locale.US, "%02x", b));
                        if (!("sha256:" + actual).equalsIgnoreCase(digest)) {
                            throw new SecurityException("فشلت مطابقة SHA-256؛ تم رفض الحزمة.");
                        }
                    } finally { download.disconnect(); }
                    final java.io.File verifiedApk = staged;
                    runOnUiThread(() -> {
                        if (isFinishing() || !ownerSession) return;
                        status.setText("تم تنزيل الحزمة ومطابقة SHA-256. جارٍ فحص الحزمة والتوقيع والإصدار…");
                        AtanOtaInstaller.requestInstall(MainActivity.this, verifiedApk);
                    });
                } finally { connection.disconnect(); }
            } catch (Exception error) {
                if (staged != null && staged.exists()) staged.delete();
                final String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                runOnUiThread(() -> {
                    if (!isFinishing() && status != null) status.setText("لم يُقبل التحديث: " + reason);
                });
            }
        }, "atan-github-ota").start();
    }

    private String appVersion() {
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            return p.versionName + " (versionCode " + (Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode) + ")";
        } catch (Exception e) { return "تعذر قراءة الإصدار"; }
    }

    private String kernelImageStatus() {
        try (InputStream in = getAssets().open("kernel/atan-kernel.elf")) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192]; long size = 0; int count;
            while ((count = in.read(buffer)) != -1) { digest.update(buffer, 0, count); size += count; }
            StringBuilder hash = new StringBuilder();
            for (byte b : digest.digest()) hash.append(String.format(Locale.US, "%02x", b));
            return "موجودة داخل APK. الحجم: " + size + " بايت\nSHA-256: " + hash + "\nالحالة: ملف مضمّن وجاهز لمحرك QEMU؛ لا يبدأ تلقائياً.";
        } catch (Exception e) { return "ملف النواة غير موجود في الأصول المضمّنة لهذه الحزمة."; }
    }

    private String permissionStatus(String permission) {
        int result = getPackageManager().checkPermission(permission, getPackageName());
        return permission.substring(permission.lastIndexOf('.') + 1) + (result == PackageManager.PERMISSION_GRANTED ? ": ممنوحة" : ": غير ممنوحة");
    }

    private String signingFingerprint() {
        try {
            byte[] cert;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                cert = info.signingInfo.getApkContentsSigners()[0].toByteArray();
            } else {
                PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNATURES);
                cert = info.signatures[0].toByteArray();
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert);
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format(Locale.US, "%02X:", b));
            if (out.length() > 0) out.setLength(out.length() - 1);
            return out.toString();
        } catch (Exception e) { return "تعذر قراءة توقيع التطبيق."; }
    }

    private String freeStorage() {
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getAbsolutePath());
            return String.format(Locale.US, "%.2f GB متاحة", stat.getAvailableBytes() / (1024.0 * 1024 * 1024));
        } catch (Exception e) { return "تعذر قراءة المساحة."; }
    }

    private String networkName() {
        ConnectivityManager cm = (ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "خدمة الشبكة غير متاحة";
        Network n = cm.getActiveNetwork();
        if (n == null) return "لا يوجد اتصال نشط";
        NetworkCapabilities c = cm.getNetworkCapabilities(n);
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "الشبكة الحالية لا تؤكد توفر الإنترنت";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "متصل عبر Wi-Fi";
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "متصل عبر بيانات الهاتف";
        return "متصل عبر شبكة أخرى";
    }

    private void checkInternet() {
        status.setText("جارٍ اختبار HTTPS مع GitHub…");
        new Thread(() -> {
            HttpURLConnection c = null; String message;
            try {
                c = (HttpURLConnection)new URL(REPO_API).openConnection();
                c.setConnectTimeout(12000); c.setReadTimeout(12000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                int code = c.getResponseCode();
                message = code == 200 ? "نجح اتصال HTTPS بمستودع ATAN OS (HTTP 200)." : "استجاب GitHub بالرمز HTTP " + code + ".";
            } catch (Exception e) { message = "تعذر الاتصال بمستودع GitHub. تحقق من الشبكة ثم أعد المحاولة."; }
            finally { if (c != null) c.disconnect(); }
            final String result = message;
            runOnUiThread(() -> { if (status != null) status.setText(result); });
        }).start();
    }

    private void downloadSource() {
        try {
            DownloadManager manager = (DownloadManager)getSystemService(DOWNLOAD_SERVICE);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(SOURCE_ZIP));
            request.setTitle("ATAN OS — Source"); request.setDescription("تنزيل أرشيف مصدر نظام ATAN OS");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setAllowedOverMetered(true); request.setAllowedOverRoaming(false);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "ATAN-OS-source.zip");
            manager.enqueue(request); status.setText("أُرسل طلب التنزيل إلى Android DownloadManager. راجع إشعار التنزيل.");
        } catch (Exception e) { status.setText("تعذر بدء التنزيل. تحقق من الاتصال والمساحة المتاحة."); }
    }
}

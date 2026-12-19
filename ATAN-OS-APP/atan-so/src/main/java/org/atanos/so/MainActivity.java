package org.atanos.so;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import java.security.cert.CertificateException;

/**
 * ATAN SO: ordinary-user client only.
 * It never starts system services, controls the operating system, or reads owner credentials.
 */
public final class MainActivity extends Activity {
    private static final int BG = 0xFF101522;
    private static final int PANEL = 0xFF1B2638;
    private static final int ACCENT = 0xFF79D7C5;
    private static final int WHITE = 0xFFF4F7FB;
    private static final int MUTED = 0xFFB5C2D1;
    private static final String TLS_PROVIDER = "content://org.atanos.controlcenter.tls/certificate";
    // The network port is an internal ATAN setting. Ordinary users choose a host only.
    private static final int ATAN_SERVER_PORT = 18765;
    private static final String DEFAULT_SERVER = "https://127.0.0.1:" + ATAN_SERVER_PORT;

    private LinearLayout content;
    private TextView status;
    private EditText serverInput;
    private EditText usernameInput;
    private EditText passwordInput;
    private String server = DEFAULT_SERVER;
    private String token;
    private String username;
    private String role;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        server = getPreferences(MODE_PRIVATE).getString("server", DEFAULT_SERVER);
        token = UserSessionStore.load(this);
        showLogin();
        if (token != null) validateSavedSession();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(0, dp(5), 0, dp(5));
        return view;
    }

    private void beginPage(String title, String subtitle) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        content.setPadding(dp(18), dp(20), dp(18), dp(28));
        content.setBackgroundColor(BG);
        scroll.addView(content);
        TextView brand = label("ATAN SO  •  مساحة المستخدم", 17, ACCENT);
        brand.setGravity(Gravity.CENTER);
        brand.setTypeface(null, Typeface.BOLD);
        content.addView(brand);
        TextView heading = label(title, 25, WHITE);
        heading.setGravity(Gravity.CENTER);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(15), 0, dp(4));
        content.addView(heading);
        TextView sub = label(subtitle, 14, MUTED);
        sub.setGravity(Gravity.CENTER);
        content.addView(sub);
        status = label("جاهز", 13, ACCENT);
        status.setPadding(dp(12), dp(10), dp(12), dp(10));
        status.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(14);
        content.addView(status, sp);
        setContentView(scroll);
    }

    private void card(String title, String body) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(9);
        content.addView(box, lp);
        TextView h = label(title, 16, WHITE);
        h.setTypeface(null, Typeface.BOLD);
        box.addView(h);
        box.addView(label(body, 14, MUTED));
    }

    private void action(String title, Runnable task) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextColor(BG);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(8);
        content.addView(button, lp);
        button.setOnClickListener(v -> task.run());
    }

    private EditText field(String hint, String value, boolean secret) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(value == null ? "" : value);
        input.setHint(hint);
        input.setTextColor(WHITE);
        input.setHintTextColor(MUTED);
        if (secret) input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        content.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    private void showLogin() {
        beginPage("تسجيل الدخول", "سجّل الدخول بحساب المستخدم العادي في ATAN Server");
        card("حدود التطبيق", "ATAN SO مخصص للمستخدم فقط. لا يحتوي أدوات إدارة ATAN OS أو حساب المالك أو تشغيل النواة أو إدارة الخادم.");
        // Keep the full HTTPS endpoint internal; the port is never shown in ATAN SO.
        serverInput = new EditText(this);
        serverInput.setText(server);
        usernameInput = field("اسم المستخدم", "", false);
        passwordInput = field("كلمة المرور", "", true);
        action("اتصال وتسجيل الدخول", this::login);
        action("إعداد عنوان الشبكة", this::showConnectionSettings);
        action("فحص اتصال الخادم", this::checkServer);
        status.setText("الاتصال الافتراضي بخادم ATAN المحلي. إدارة الخادم والمنفذ تتم من ATAN King Control.");
    }

    private String cleanServer() throws Exception {
        String value = serverInput.getText().toString().trim().replaceAll("/+$", "");
        UserRolePolicy.validateServerBase(value);
        return value;
    }

    private void login() {
        final String base;
        final String user = usernameInput.getText().toString().trim();
        final String pass = passwordInput.getText().toString();
        try { base = cleanServer(); }
        catch (Exception error) { status.setText("عنوان الخادم غير صالح: " + error.getMessage()); return; }
        if (user.isEmpty() || pass.isEmpty()) { status.setText("أدخل اسم المستخدم وكلمة المرور."); return; }
        if (user.length() > 32 || pass.length() > 256) {
            status.setText("اسم المستخدم لا يتجاوز 32 محرفاً وكلمة المرور 256 محرفاً.");
            return;
        }
        status.setText("جارٍ التحقق من الاتصال والحساب...");
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("username", user);
                body.put("password", pass);
                JSONObject response = api(base, "POST", "/api/v1/login", null, body);
                JSONObject account = response.getJSONObject("user");
                String accountRole = account.optString("role", "");
                String sessionToken = response.optString("token", "");
                if (!UserRolePolicy.isOrdinaryUser(accountRole)) {
                    revokeToken(base, sessionToken);
                    throw new SecurityException("هذا التطبيق يقبل حسابات المستخدمين فقط. حساب المالك مخصص لـ ATAN King Control.");
                }
                if (sessionToken.isEmpty()) throw new SecurityException("لم يُرجع الخادم رمز جلسة صالحاً.");
                UserSessionStore.save(this, sessionToken);
                server = base;
                token = sessionToken;
                username = account.optString("display_name", account.optString("username", user));
                role = "user";
                getPreferences(MODE_PRIVATE).edit().putString("server", base).apply();
                runOnUiThread(() -> {
                    if (passwordInput != null) passwordInput.setText("");
                    showHome();
                });
            } catch (Exception error) {
                runOnUiThread(() -> status.setText("تعذر تسجيل الدخول: " + safeMessage(error)));
            }
        }, "atan-so-login").start();
    }

    private void validateSavedSession() {
        new Thread(() -> {
            try {
                JSONObject me = api(server, "GET", "/api/v1/me", token, null);
                JSONObject account = me.optJSONObject("user");
                if (account == null || !UserRolePolicy.isOrdinaryUser(account.optString("role"))) {
                    revokeToken(server, token);
                    throw new SecurityException("الجلسة ليست جلسة مستخدم.");
                }
                username = account.optString("display_name", account.optString("username", "مستخدم ATAN"));
                role = "user";
                runOnUiThread(this::showHome);
            } catch (Exception error) {
                UserSessionStore.clear(this);
                token = null;
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        showLogin();
                        status.setText("انتهت الجلسة أو تعذر التحقق منها. سجّل الدخول مجدداً.");
                    }
                });
            }
        }, "atan-so-session-check").start();
    }

    private void showHome() {
        beginPage("مساحة المستخدم", "مرحباً " + (username == null ? "بك" : username));
        card("نوع الحساب", "مستخدم عادي • لا توجد صلاحيات مالك أو إدارة.");
        card("اتصال الخادم", describeServer());
        action("ملفي الشخصي", this::showProfile);
        action("طلباتي إلى مركز ATAN", this::loadRequests);
        action("إرسال طلب ميزة", () -> sendRequest("feature"));
        action("إرسال بلاغ حماية", () -> sendRequest("security"));
        action("الإبلاغ عن فقدان الجهاز", () -> sendRequest("theft"));
        action("صندوق الرسائل", this::loadMessages);
        action("إرسال رسالة", this::sendMessage);
        action("إعدادات الاتصال", this::showConnectionSettings);
        action("حول ATAN SO", this::showAbout);
        action("تسجيل الخروج", this::logout);
        status.setText("تم التحقق من جلسة المستخدم لدى الخادم.");
    }

    private void showAbout() {
        beginPage("حول ATAN SO", "تطبيق مستقل للمستخدمين العاديين");
        card("الإصدار", "0.1.0-alpha01");
        card("الخصوصية", "لا يطلب التطبيق الموقع أو جهات الاتصال أو ملفات الجهاز. بيانات الملف الشخصي محلية، والرسائل والطلبات ترسل إلى خادم ATAN عبر HTTPS.");
        card("الحماية", "يقبل التطبيق حساب user فقط، ويتحقق من شهادة TLS المثبتة، ويخزن رمز الجلسة مشفراً باستخدام Android Keystore.");
        card("حدود الصلاحيات", "لا يحتوي التطبيق أدوات المالك أو إدارة الخادم أو تشغيل النواة أو التحكم في ATAN OS. هذه المهام تبقى في ATAN King Control.");
        action("عودة", this::showHome);
    }

    private void showConnectionSettings() {
        beginPage("إعداد اتصال ATAN", "اتصال HTTPS مع تثبيت بصمة شهادة الخادم");
        card("على هذا الهاتف", "يُكتشف خادم ATAN المحلي تلقائياً عبر ATAN King Control. لا تحتاج إلى إدخال عنوان أو منفذ.");
        card("على شبكة أخرى", "أدخل عنوان IP أو اسم المضيف فقط، دون رقم منفذ. يتحكم ATAN King Control في منفذ الخدمة داخلياً. احصل على بصمة SHA-256 من المالك عبر قناة موثوقة.");
        final String currentHost = serverHost(server);
        EditText host = field("عنوان IP أو اسم المضيف فقط", currentHost, false);
        String savedFingerprint = getPreferences(MODE_PRIVATE).getString("server_fingerprint", "");
        EditText fingerprint = field("بصمة SHA-256 (اختيارية، 64 خانة hex)", savedFingerprint, false);
        action("حفظ إعداد الاتصال", () -> {
            try {
                String value = serverBaseForHost(host.getText().toString());
                String pin = UserRolePolicy.normalizeFingerprint(fingerprint.getText().toString());
                server = value;
                if (serverInput != null) serverInput.setText(server);
                getPreferences(MODE_PRIVATE).edit()
                        .putString("server", server)
                        .putString("server_fingerprint", pin)
                        .apply();
                showHome();
                status.setText(pin.isEmpty()
                        ? "حُفظ عنوان المضيف. ستُستخدم شهادة ATAN من مركز التحكم على هذا الهاتف."
                        : "حُفظ عنوان المضيف وبصمة شهادة الخادم المثبّتة.");
            } catch (Exception error) {
                status.setText("لم تُحفظ الإعدادات: " + safeMessage(error));
            }
        });
        action("عودة", this::showHome);
    }

    private String serverHost(String base) {
        try { return new URL(base).getHost(); }
        catch (Exception ignored) { return "127.0.0.1"; }
    }

    private String describeServer() {
        String host = serverHost(server);
        if ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)
                || "::1".equals(host) || "[::1]".equals(host)) {
            return "الخادم المحلي — يديره ATAN King Control";
        }
        return "خادم ATAN على المضيف: " + host + " — المنفذ مضبوط من مركز الملك";
    }

    private String serverBaseForHost(String input) throws Exception {
        String host = input == null ? "" : input.trim();
        if (host.startsWith("https://")) host = host.substring("https://".length());
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.contains("/") || host.contains("?")
                || host.contains("#") || host.contains("@") || host.matches(".*\\\\s+.*")) {
            throw new SecurityException("أدخل اسم المضيف أو عنوان IP فقط، دون مسار أو منفذ.");
        }
        if (host.contains(":") && !(host.startsWith("[") && host.endsWith("]"))) {
            host = "[" + host + "]";
        }
        URL parsed = new URL("https://" + host + ":" + ATAN_SERVER_PORT);
        String value = "https://" + parsed.getHost() + ":" + ATAN_SERVER_PORT;
        UserRolePolicy.validateServerBase(value);
        return value;
    }

    private void checkServer() {
        final String base;
        try { base = cleanServer(); }
        catch (Exception error) { status.setText("عنوان غير صالح: " + safeMessage(error)); return; }
        status.setText("جارٍ فحص خادم ATAN...");
        new Thread(() -> {
            try {
                JSONObject result = api(base, "GET", "/api/status", null, null);
                runOnUiThread(() -> status.setText("الخادم: " + result.optString("system")
                        + " • " + result.optString("status") + " • API " + result.optString("api_version")));
            } catch (Exception error) {
                runOnUiThread(() -> status.setText("فشل الفحص: " + safeMessage(error)));
            }
        }, "atan-so-health").start();
    }

    private void loadRequests() {
        beginPage("طلباتي", "يعرض الخادم الطلبات المرتبطة بحسابك فقط");
        status.setText("جارٍ تحميل طلباتك...");
        new Thread(() -> {
            try {
                JSONObject result = api(server, "GET", "/api/v1/requests", token, null);
                JSONArray rows = result.optJSONArray("requests");
                StringBuilder text = new StringBuilder();
                if (rows != null) for (int i = 0; i < rows.length(); i++) {
                    JSONObject item = rows.getJSONObject(i);
                    text.append("طلب #").append(item.optLong("id")).append("\n")
                        .append(item.optString("title")).append("\n")
                        .append("الحالة: ").append(item.optString("status")).append("\n")
                        .append(item.optString("owner_note")).append("\n\n");
                }
                String display = text.length() == 0 ? "لا توجد طلبات." : text.toString();
                runOnUiThread(() -> {
                    card("الطلبات", display);
                    action("عودة", this::showHome);
                    status.setText("اكتمل تحميل طلبات الحساب.");
                });
            } catch (Exception error) {
                runOnUiThread(() -> status.setText("تعذر تحميل الطلبات: " + safeMessage(error)));
            }
        }, "atan-so-requests").start();
    }

    private void sendRequest(String category) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText title = new EditText(this);
        EditText body = new EditText(this);
        body.setMinLines(3);
        form.addView(title);
        form.addView(body);
        String dialogTitle = category.equals("security") ? "بلاغ حماية"
                : category.equals("theft") ? "بلاغ فقدان الجهاز" : "طلب ميزة";
        String titleHint = category.equals("security") ? "عنوان البلاغ الأمني"
                : category.equals("theft") ? "عنوان بلاغ الفقدان" : "عنوان طلب الميزة";
        title.setHint(titleHint);
        body.setHint("اكتب التفاصيل دون كلمات مرور أو رموز استرداد.");
        new AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setView(form)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إرسال", (dialog, which) -> {
                String t = title.getText().toString().trim();
                String b = body.getText().toString().trim();
                if (t.isEmpty() || b.isEmpty()) { status.setText("العنوان والتفاصيل مطلوبان."); return; }
                if (t.length() > 120 || b.length() > 4000) {
                    status.setText("العنوان بحد أقصى 120 محرفاً والتفاصيل 4000 محرف.");
                    return;
                }
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("title", t);
                        payload.put("category", category);
                        payload.put("body", b);
                        JSONObject result = api(server, "POST", "/api/v1/requests", token, payload);
                        runOnUiThread(() -> status.setText("تم إرسال الطلب. رقمه: " + result.optLong("request_id")));
                    } catch (Exception error) {
                        runOnUiThread(() -> status.setText("فشل الإرسال: " + safeMessage(error)));
                    }
                }, "atan-so-submit-request").start();
            }).show();
    }

    private void loadMessages() {
        beginPage("صندوق الرسائل", "رسائلك المرتبطة بحساب المستخدم");
        status.setText("جارٍ تحميل الرسائل...");
        new Thread(() -> {
            try {
                JSONObject result = api(server, "GET", "/api/v1/messages", token, null);
                JSONArray rows = result.optJSONArray("messages");
                StringBuilder text = new StringBuilder();
                if (rows != null) for (int i = 0; i < rows.length(); i++) {
                    JSONObject item = rows.getJSONObject(i);
                    text.append("#").append(item.optLong("id")).append("  ")
                        .append(item.optString("sender")).append(" → ")
                        .append(item.optString("recipient")).append("\n")
                        .append(item.optString("body")).append("\n\n");
                }
                String display = text.length() == 0 ? "لا توجد رسائل." : text.toString();
                runOnUiThread(() -> {
                    card("الرسائل", display);
                    action("عودة", this::showHome);
                    status.setText("اكتمل تحميل صندوق الرسائل.");
                });
            } catch (Exception error) {
                runOnUiThread(() -> status.setText("تعذر تحميل الرسائل: " + safeMessage(error)));
            }
        }, "atan-so-messages").start();
    }

    private void sendMessage() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText recipient = new EditText(this);
        recipient.setHint("اسم حساب المستلم");
        EditText body = new EditText(this);
        body.setHint("نص الرسالة");
        body.setMinLines(3);
        form.addView(recipient);
        form.addView(body);
        new AlertDialog.Builder(this).setTitle("رسالة جديدة").setView(form)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إرسال", (dialog, which) -> {
                String to = recipient.getText().toString().trim();
                String message = body.getText().toString().trim();
                if (to.isEmpty() || message.isEmpty()) { status.setText("المستلم والرسالة مطلوبان."); return; }
                if (to.length() > 32 || message.length() > 4000) {
                    status.setText("اسم المستلم بحد أقصى 32 محرفاً والرسالة 4000 محرف.");
                    return;
                }
                new Thread(() -> {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("recipient", to);
                        payload.put("body", message);
                        JSONObject result = api(server, "POST", "/api/v1/messages", token, payload);
                        runOnUiThread(() -> status.setText("أُرسلت الرسالة. رقمها: " + result.optLong("message_id")));
                    } catch (Exception error) {
                        runOnUiThread(() -> status.setText("فشل إرسال الرسالة: " + safeMessage(error)));
                    }
                }, "atan-so-send-message").start();
            }).show();
    }

    private void showProfile() {
        beginPage("ملفي الشخصي", "بيانات عرض محلية على هذا الهاتف؛ لا تغيّر حساب الخادم أو الصلاحيات");
        android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        String displayName = prefs.getString("profile_name", username == null ? "" : username);
        String bio = prefs.getString("profile_bio", "");
        card("اسم العرض", displayName.isEmpty() ? "لم يُحدد بعد" : displayName);
        card("نبذة", bio.isEmpty() ? "لا توجد نبذة" : bio);
        action("تعديل الملف الشخصي", () -> {
            LinearLayout form = new LinearLayout(this);
            form.setOrientation(LinearLayout.VERTICAL);
            EditText name = new EditText(this);
            name.setSingleLine(true);
            name.setHint("اسم العرض");
            name.setText(prefs.getString("profile_name", username == null ? "" : username));
            EditText about = new EditText(this);
            about.setHint("نبذة قصيرة (اختيارية)");
            about.setMinLines(2);
            about.setText(prefs.getString("profile_bio", ""));
            form.addView(name);
            form.addView(about);
            new AlertDialog.Builder(this).setTitle("تعديل الملف الشخصي").setView(form)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("حفظ", (dialog, which) -> {
                    String nextName = name.getText().toString().trim();
                    if (nextName.isEmpty()) {
                        status.setText("اسم العرض مطلوب.");
                        return;
                    }
                    prefs.edit().putString("profile_name", nextName)
                        .putString("profile_bio", about.getText().toString().trim()).apply();
                    showProfile();
                }).show();
        });
        action("عودة", this::showHome);
    }

    private void revokeToken(String base, String value) {
        if (value == null || value.isEmpty()) return;
        try { api(base, "POST", "/api/v1/logout", value, new JSONObject()); }
        catch (Exception ignored) { }
    }

    private void logout() {
        String active = token;
        token = null;
        UserSessionStore.clear(this);
        new Thread(() -> {
            try { if (active != null) api(server, "POST", "/api/v1/logout", active, new JSONObject()); }
            catch (Exception ignored) { }
        }, "atan-so-logout").start();
        username = null;
        role = null;
        showLogin();
        status.setText("تم إنهاء الجلسة المحلية.");
    }

    private JSONObject api(String base, String method, String path, String bearer, JSONObject body)
            throws Exception {
        UserRolePolicy.validateServerBase(base);
        if (path == null || !path.startsWith("/") || path.contains("..")) {
            throw new SecurityException("مسار API غير صالح.");
        }
        HttpsURLConnection connection = null;
        try {
            URL target = new URL(base + path);
            if (!"https".equalsIgnoreCase(target.getProtocol())) throw new SecurityException("HTTP غير مسموح.");
            connection = (HttpsURLConnection) target.openConnection();
            final byte[] expectedFingerprint = expectedServerFingerprint();
            connection.setSSLSocketFactory(pinnedContext(expectedFingerprint).getSocketFactory());
            // The server uses a self-signed device certificate without a DNS SAN.
            // The exact SHA-256 certificate pin is checked by both TLS trust and hostname callbacks.
            connection.setHostnameVerifier((host, session) -> {
                try {
                    if (host == null || host.isEmpty()) return false;
                    X509Certificate peer = (X509Certificate) session.getPeerCertificates()[0];
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(peer.getEncoded());
                    return MessageDigest.isEqual(expectedFingerprint, actual);
                } catch (Exception error) {
                    return false;
                }
            });
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod(method);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "application/json");
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 400 ? connection.getInputStream() : connection.getErrorStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (stream != null) try (InputStream in = stream) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            String raw = output.toString("UTF-8");
            JSONObject response = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (code < 200 || code >= 300) throw new Exception(response.optString("message",
                    response.optString("error", "HTTP " + code)));
            return response;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private byte[] expectedServerFingerprint() throws Exception {
        String configured = getPreferences(MODE_PRIVATE).getString("server_fingerprint", "");
        if (!configured.trim().isEmpty()) {
            String normalized = UserRolePolicy.normalizeFingerprint(configured);
            return hexToBytes(normalized);
        }
        X509Certificate certificate = readServerCertificate();
        certificate.checkValidity();
        return MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
    }

    private byte[] hexToBytes(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int index = i * 2;
            bytes[i] = (byte) Integer.parseInt(value.substring(index, index + 2), 16);
        }
        return bytes;
    }

    private SSLContext pinnedContext(byte[] expectedFingerprint) throws Exception {
        X509TrustManager trust = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException { throw new CertificateException("Client certificates are not used."); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing server certificate.");
                try {
                    chain[0].checkValidity();
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(expectedFingerprint, actual)) {
                        throw new CertificateException("ATAN TLS certificate fingerprint mismatch.");
                    }
                } catch (CertificateException error) { throw error; }
                catch (Exception error) { throw new CertificateException("TLS certificate verification failed.", error); }
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new javax.net.ssl.TrustManager[]{trust}, new SecureRandom());
        return ssl;
    }

    private X509Certificate readServerCertificate() throws Exception {
        ContentResolver resolver = getContentResolver();
        final Cursor result;
        try {
            result = resolver.query(Uri.parse(TLS_PROVIDER), null, null, null, null);
        } catch (Exception error) {
            throw new SecurityException("مزود شهادة ATAN غير متاح. على هاتف مستخدم آخر أدخل بصمة SHA-256 من ATAN King Control.", error);
        }
        if (result == null) {
            throw new SecurityException("شهادة الخادم غير متاحة. أدخل بصمة SHA-256 المعروضة في ATAN King Control من إعدادات الاتصال.");
        }
        try (Cursor cursor = result) {
            if (!cursor.moveToFirst()) {
                throw new SecurityException("شهادة الخادم غير متاحة. أدخل بصمة SHA-256 المعروضة في ATAN King Control من إعدادات الاتصال.");
            }
            int column = cursor.getColumnIndex("certificate_der_base64");
            if (column < 0) throw new SecurityException("بيانات شهادة TLS غير مكتملة.");
            byte[] der = android.util.Base64.decode(cursor.getString(column), android.util.Base64.DEFAULT);
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new java.io.ByteArrayInputStream(der));
        }
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null ? error.getClass().getSimpleName() : message;
    }

    @Override public void onBackPressed() {
        if (token != null && "user".equals(role)) showHome();
        else showLogin();
    }
}

package org.atanos.controlcenter;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Owner-gated, digest-checked self-update flow for the separate King Control APK. */
public final class KingOtaUpdater {
    private static final String API = "https://api.github.com/repos/Atanjav/atan-done-android";
    private KingOtaUpdater() {}

    public static void checkAndInstall(Activity activity, TextView status, String token, boolean owner) {
        if (!owner || token == null || token.length() < 24) {
            status.setText("يتطلب تحديث مركز الملك جلسة مالك موثقة.");
            return;
        }
        status.setText("جارٍ البحث عن إصدار ATAN OS المنشور…");
        new Thread(() -> {
            File staged = null;
            try {
                HttpURLConnection api = (HttpURLConnection) new URL(API + "/releases?per_page=100").openConnection();
                api.setConnectTimeout(15000);
                api.setReadTimeout(20000);
                api.setRequestProperty("Accept", "application/vnd.github+json");
                api.setRequestProperty("User-Agent", "ATAN-King-Control-Updater");
                api.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                JSONObject selected = null;
                try {
                    if (api.getResponseCode() != 200) throw new java.io.IOException("تعذر قراءة GitHub Releases.");
                    JSONArray releases = new JSONArray(readBounded(api.getInputStream(), 1024 * 1024));
                    for (int i = 0; i < releases.length(); i++) {
                        JSONObject item = releases.getJSONObject(i);
                        if (item.optString("tag_name").startsWith("atan-os-")
                                && !item.optBoolean("draft", true) && !item.optBoolean("prerelease", true)) {
                            selected = item; break;
                        }
                    }
                } finally { api.disconnect(); }
                if (selected == null) throw new java.io.IOException("لا يوجد إصدار مستقر من ATAN OS منشور بعد.");
                JSONObject asset = null;
                JSONArray assets = selected.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject candidate = assets.getJSONObject(i);
                    if ("king-control-release.apk".equals(candidate.optString("name"))) { asset = candidate; break; }
                }
                if (asset == null) throw new java.io.IOException("لم تُرفق حزمة مركز الملك بهذا الإصدار.");
                String digest = asset.optString("digest", "");
                if (!digest.matches("sha256:[0-9a-fA-F]{64}")) throw new SecurityException("بصمة SHA-256 غير متاحة.");
                long expected = asset.optLong("size", -1);
                if (expected <= 0 || expected > 300L * 1024 * 1024) throw new SecurityException("حجم الحزمة غير مقبول.");
                File dir = new File(activity.getFilesDir(), "ota");
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("تعذر تجهيز مجلد التحديث.");
                staged = new File(dir, "king-control-release.apk");
                HttpURLConnection download = (HttpURLConnection) new URL(asset.getString("browser_download_url")).openConnection();
                download.setConnectTimeout(20000);
                download.setReadTimeout(30000);
                download.setRequestProperty("User-Agent", "ATAN-King-Control-Updater");
                try {
                    if (download.getResponseCode() != 200) throw new java.io.IOException("فشل تنزيل APK.");
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    long total = 0;
                    try (InputStream in = download.getInputStream(); FileOutputStream out = new FileOutputStream(staged, false)) {
                        byte[] buffer = new byte[16384]; int n;
                        while ((n = in.read(buffer)) != -1) {
                            total += n;
                            if (total > expected || total > 300L * 1024 * 1024) throw new java.io.IOException("تجاوز الملف الحجم المتوقع.");
                            sha.update(buffer, 0, n); out.write(buffer, 0, n);
                        }
                        out.getFD().sync();
                    }
                    if (total != expected || !("sha256:" + hex(sha.digest())).equalsIgnoreCase(digest))
                        throw new SecurityException("فشل التحقق من حجم الملف أو SHA-256.");
                } finally { download.disconnect(); }
                File ready = staged;
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing()) {
                        status.setText("تم التحقق من حزمة مركز الملك؛ جارٍ فحص الحزمة والتوقيع والإصدار.");
                        install(activity, ready);
                    }
                });
            } catch (Exception error) {
                if (staged != null) staged.delete();
                String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                activity.runOnUiThread(() -> { if (!activity.isFinishing()) status.setText("لم يُقبل تحديث مركز الملك: " + message); });
            }
        }, "atan-king-ota").start();
    }

    private static void install(Activity a, File apk) {
        try {
            int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageManager pm = a.getPackageManager();
            PackageInfo installed = pm.getPackageInfo(a.getPackageName(), flags);
            PackageInfo candidate = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (candidate == null || !a.getPackageName().equals(candidate.packageName))
                throw new SecurityException("حزمة APK لا تطابق مركز الملك المثبت.");
            if (!signers(installed).equals(signers(candidate)) || signers(installed).isEmpty())
                throw new SecurityException("شهادة التوقيع لا تطابق التطبيق المثبت.");
            long oldCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
            long newCode = Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode;
            if (newCode <= oldCode) throw new SecurityException("رقم الإصدار ليس أحدث من المثبت.");
            if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
                new AlertDialog.Builder(a).setTitle("السماح بتحديث مركز الملك")
                    .setMessage("افتح إعداد Android للسماح بمصدر التثبيت، ثم ارجع واضغط التحديث مرة أخرى. سيظل Android يطلب موافقتك النهائية.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("فتح الإعدادات", (d,w) -> a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.getPackageName())))).show();
                return;
            }
            new AlertDialog.Builder(a).setTitle("تحديث مركز الملك جاهز")
                .setMessage("تم التحقق من الحزمة والتوقيع والإصدار. سيطلب Android موافقتك النهائية. لن يحذف هذا التحديث بيانات مركز الملك.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("متابعة التثبيت", (d,w) -> {
                    Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".ota.files", apk);
                    Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                    intent.setDataAndType(uri, "application/vnd.android.package-archive");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
                    a.startActivity(intent);
                }).show();
        } catch (Exception e) {
            Toast.makeText(a, "رفض تحديث مركز الملك: " + (e.getMessage() == null ? "خطأ" : e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private static List<String> signers(PackageInfo info) throws Exception {
        android.content.pm.Signature[] signatures = Build.VERSION.SDK_INT >= 28 && info.signingInfo != null
                ? info.signingInfo.getApkContentsSigners() : info.signatures;
        List<String> out = new ArrayList<>();
        if (signatures != null) for (android.content.pm.Signature signature : signatures)
            out.add(hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())));
        Collections.sort(out);
        return out;
    }
    private static String readBounded(InputStream in, int limit) throws Exception {
        try (InputStream input = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = input.read(buffer)) != -1) {
                if (out.size() + n > limit) throw new java.io.IOException("استجابة GitHub كبيرة جداً.");
                out.write(buffer, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b));
        return out.toString();
    }
}

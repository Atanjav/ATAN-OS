package org.atanos.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Safe Android package-install handoff for a previously downloaded ATAN OTA APK.
 * The caller must only invoke this after the OTA manifest and payload have been
 * authenticated. This class independently checks package identity and that the
 * APK is signed by the same certificate as the installed app before asking the
 * device owner to approve Android's installer UI.
 */
public final class AtanOtaInstaller {
    private static final String FILE_PROVIDER_SUFFIX = ".ota.files";
    private static final String OTA_DIRECTORY = "ota";

    private AtanOtaInstaller() { }

    public static void requestInstall(Activity activity, File apkFile) {
        if (activity == null || activity.isFinishing()) return;
        try {
            File otaRoot = new File(activity.getFilesDir(), OTA_DIRECTORY).getCanonicalFile();
            File apk = apkFile.getCanonicalFile();
            if (!apk.getPath().startsWith(otaRoot.getPath() + File.separator)
                    || !apk.isFile() || apk.length() <= 0) {
                throw new SecurityException("ملف التحديث ليس داخل مساحة OTA الآمنة.");
            }
            verifyInstalledPackageAndSigner(activity, apk);
            showOwnerConsent(activity, apk);
        } catch (Exception error) {
            Toast.makeText(activity,
                    "رفض تثبيت التحديث: " + safeMessage(error), Toast.LENGTH_LONG).show();
        }
    }

    private static void showOwnerConsent(Activity activity, File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                    .setTitle("السماح بتثبيت تحديث ATAN OS")
                    .setMessage("يتطلب Android السماح لهذا التطبيق بفتح مُثبّت الحزم. "
                            + "هذا لا يمنح ATAN صلاحية التثبيت الصامت. بعد العودة، "
                            + "اضغط تثبيت التحديث مرة أخرى لمراجعة الموافقة النهائية.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("فتح إعداد Android", (dialog, which) -> {
                        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(settings);
                    })
                    .show();
            return;
        }

        new AlertDialog.Builder(activity)
                .setTitle("تحديث ATAN OS جاهز للتثبيت")
                .setMessage("تم التحقق من اسم الحزمة وشهادة التوقيع المطابقة للتطبيق المثبت. "
                        + "سيطلب Android موافقتك لإكمال تحديث النسخة الحالية. "
                        + "لن يحذف ATAN التطبيق أو يمسح قاعدة بيانات المالك أو ملفاتك. "
                        + "إذا رفض Android التحديث أو تعذر تثبيته، ستبقى النسخة الحالية كما هي.")
                .setNegativeButton("إلغاء", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("متابعة التثبيت", (dialog, which) -> launchAndroidInstaller(activity, apk))
                .show();
    }

    private static void launchAndroidInstaller(Activity activity, File apk) {
        try {
            Uri contentUri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + FILE_PROVIDER_SUFFIX, apk);
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            install.setDataAndType(contentUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            activity.startActivity(install);
        } catch (Exception error) {
            Toast.makeText(activity,
                    "لم يتم فتح مُثبّت Android: " + safeMessage(error), Toast.LENGTH_LONG).show();
        }
    }

    private static void verifyInstalledPackageAndSigner(Activity activity, File apk) throws Exception {
        PackageManager pm = activity.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = pm.getPackageInfo(activity.getPackageName(), flags);
        PackageInfo candidate = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (candidate == null || candidate.packageName == null
                || !activity.getPackageName().equals(candidate.packageName)) {
            throw new SecurityException("حزمة APK لا تطابق تطبيق ATAN OS المثبت.");
        }
        List<String> installedSigners = signerDigests(installed);
        List<String> candidateSigners = signerDigests(candidate);
        if (installedSigners.isEmpty() || !installedSigners.equals(candidateSigners)) {
            throw new SecurityException("شهادة توقيع التحديث لا تطابق شهادة التطبيق المثبت.");
        }
        long installedVersion = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        long candidateVersion = Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode;
        if (candidateVersion <= installedVersion) {
            throw new SecurityException("الإصدار المرشح ليس أحدث من الإصدار المثبت؛ تم منع الرجوع أو إعادة التثبيت.");
        }
    }

    private static List<String> signerDigests(PackageInfo info) throws Exception {
        android.content.pm.Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            signatures = info.signingInfo.getApkContentsSigners();
        } else {
            signatures = info.signatures;
        }
        List<String> result = new ArrayList<>();
        if (signatures != null) {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            for (android.content.pm.Signature signature : signatures) {
                byte[] digest = sha256.digest(signature.toByteArray());
                StringBuilder hex = new StringBuilder();
                for (byte value : digest) hex.append(String.format(java.util.Locale.US, "%02x", value));
                result.add(hex.toString());
            }
        }
        Collections.sort(result);
        return result;
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty()
                ? error.getClass().getSimpleName() : message;
    }
}

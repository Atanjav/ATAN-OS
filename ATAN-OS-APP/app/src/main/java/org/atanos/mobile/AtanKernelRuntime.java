package org.atanos.mobile;

import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Runs the bundled AArch64 QEMU system emulator as an app-owned child process. */
public final class AtanKernelRuntime {
    public interface Listener {
        void onState(String state);
        void onOutput(String line);
        void onExit(int exitCode);
    }

    private volatile Process process;
    private volatile boolean startRequested;
    private volatile Listener listener;

    public synchronized boolean isRunning() {
        return startRequested || process != null;
    }

    public void start(Context context, Listener callback) {
        synchronized (this) {
            if (isRunning()) {
                callback.onState("محرك QEMU يعمل بالفعل أو يجري تشغيله.");
                return;
            }
            startRequested = true;
            listener = callback;
        }

        new Thread(() -> launch(context.getApplicationContext()), "atan-qemu-launch").start();
    }

    private void launch(Context context) {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                throw new IllegalStateException("يتطلب محرك QEMU الحالي Android 10 أو أحدث.");
            }
            if (!"arm64-v8a".equals(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "")) {
                throw new IllegalStateException("يتطلب محرك ATAN إصدار Android بمعمارية arm64-v8a.");
            }

            File executable = new File(context.getApplicationInfo().nativeLibraryDir,
                    "libqemu-system-aarch64.so");
            if (!executable.isFile() || !executable.canExecute()) {
                throw new IllegalStateException("محرك QEMU غير موجود أو لا يملك صلاحية التنفيذ داخل APK.");
            }

            File kernel = copyKernelAsset(context);
            File disk = preparePersistentDisk(context);
            File temp = new File(context.getCacheDir(), "atan-qemu");
            if (!temp.exists() && !temp.mkdirs()) {
                throw new IllegalStateException("تعذر إنشاء مجلد العمل الخاص بالمحرك.");
            }

            ProcessBuilder builder = new ProcessBuilder(
                    executable.getAbsolutePath(),
                    "-global", "virtio-mmio.force-legacy=false",
                    "-machine", "virt",
                    "-cpu", "cortex-a57",
                    "-m", "256M",
                    "-smp", "1",
                    "-nographic",
                    "-monitor", "none",
                    "-serial", "stdio",
                    "-no-reboot",
                    "-drive", "file=" + disk.getAbsolutePath() + ",if=none,format=raw,id=atan-data",
                    "-device", "virtio-blk-device,drive=atan-data",
                    "-kernel", kernel.getAbsolutePath()
            );
            builder.redirectErrorStream(true);
            builder.environment().put("TMPDIR", temp.getAbsolutePath());
            builder.environment().put("HOME", context.getFilesDir().getAbsolutePath());
            builder.environment().put("LC_ALL", "C");

            Process child = builder.start();
            synchronized (this) {
                if (!startRequested) {
                    child.destroy();
                    return;
                }
                process = child;
            }
            notifyState("بدأت عملية QEMU؛ ننتظر مخرجات نواة ATAN…");

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    Listener current = listener;
                    if (current != null) current.onOutput(line);
                }
            }

            int exit = child.waitFor();
            synchronized (this) {
                if (process == child) process = null;
                startRequested = false;
            }
            Listener current = listener;
            if (current != null) current.onExit(exit);
        } catch (Exception error) {
            synchronized (this) {
                process = null;
                startRequested = false;
            }
            notifyState("تعذر تشغيل محرك QEMU: " + error.getMessage());
        }
    }

    public void stop() {
        Process child;
        synchronized (this) {
            child = process;
            if (child == null) {
                startRequested = false;
                notifyState("لا توجد عملية QEMU نشطة؛ إن كان الإعداد جارياً فسيُلغى عند اكتماله.");
                return;
            }
            startRequested = false;
        }
        notifyState("جارٍ إيقاف محرك QEMU…");
        new Thread(() -> {
            child.destroy();
            try {
                child.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (Build.VERSION.SDK_INT >= 26 && child.isAlive()) child.destroyForcibly();
        }, "atan-qemu-stop").start();
    }

    private File preparePersistentDisk(Context context) throws Exception {
        final long diskBytes = 16L * 1024L * 1024L;
        final byte[] initToken = "ATAN-DISK-NEW-v1".getBytes(StandardCharsets.US_ASCII);
        File disk = new File(context.getFilesDir(), "atan-data.img");
        if (disk.exists() && disk.length() != 0L && disk.length() != diskBytes) {
            throw new IllegalStateException("حجم قرص ATAN الموجود غير متوافق؛ لم يتم تغييره أو حذفه.");
        }
        if (!disk.exists() || disk.length() == 0L) {
            try (RandomAccessFile file = new RandomAccessFile(disk, "rw")) {
                file.setLength(diskBytes);
                file.getFD().sync();
            }
        }
        if (disk.length() != diskBytes) {
            throw new IllegalStateException("تعذر تجهيز قرص ATAN الدائم بالحجم المطلوب.");
        }

        // Authorize first-time formatting only when the entire image is blank.
        // A non-empty existing image is never rewritten or silently reformatted.
        boolean blank = true;
        byte[] buffer = new byte[65536];
        try (RandomAccessFile file = new RandomAccessFile(disk, "r")) {
            int count;
            while ((count = file.read(buffer)) != -1) {
                for (int i = 0; i < count; i++) {
                    if (buffer[i] != 0) {
                        blank = false;
                        break;
                    }
                }
                if (!blank) break;
            }
        }
        if (blank) {
            byte[] markerSector = new byte[512];
            System.arraycopy(initToken, 0, markerSector, 0, initToken.length);
            try (RandomAccessFile file = new RandomAccessFile(disk, "rw")) {
                file.seek(diskBytes - 512L);
                file.write(markerSector);
                file.getFD().sync();
            }
            if (disk.length() != diskBytes) {
                throw new IllegalStateException("تغير حجم قرص ATAN أثناء كتابة علامة التهيئة.");
            }
        }
        return disk;
    }

    private File copyKernelAsset(Context context) throws Exception {
        File target = new File(context.getFilesDir(), "atan-kernel.elf");
        File partial = new File(context.getFilesDir(), "atan-kernel.elf.part");
        try (InputStream input = context.getAssets().open("kernel/atan-kernel.elf");
             FileOutputStream output = new FileOutputStream(partial)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
        if (!partial.renameTo(target)) {
            partial.delete();
            throw new IllegalStateException("تعذر تجهيز ملف نواة ATAN للتشغيل.");
        }
        return target;
    }

    private void notifyState(String message) {
        Listener current = listener;
        if (current != null) current.onState(message);
    }
}

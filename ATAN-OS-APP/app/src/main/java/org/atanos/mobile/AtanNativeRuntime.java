package org.atanos.mobile;

import android.util.Log;

import java.io.File;

/**
 * Experimental aNS runtime bridge.
 *
 * It is deliberately not selected by AtanService yet: current-kernel parity and
 * real-device validation must pass before the production runtime can switch
 * away from QEMU.
 */
public final class AtanNativeRuntime {
    private static final String TAG = "ATAN_aNS";

    static {
        System.loadLibrary("atan_ans");
    }

    public interface Listener {
        void onState(String state);
        void onOutput(String line);
        void onExit(int status);
    }

    private volatile long handle;
    private volatile Thread worker;
    private volatile Listener listener;

    private native long nativeCreate(String kernelPath, String diskPath);
    private native int nativeRun(long handle);
    private native void nativeRequestStop(long handle);
    private native void nativeDestroy(long handle);

    public synchronized boolean isRunning() {
        return handle != 0L && worker != null && worker.isAlive();
    }

    /**
     * Opens only an existing kernel ELF and existing persistent disk image.
     * The native layer rejects a disk that is not exactly 16 MiB.
     */
    public synchronized boolean start(File kernel, File disk, Listener callback) {
        if (isRunning()) {
            callback.onState("محرك aNS يعمل بالفعل.");
            return false;
        }
        if (kernel == null || !kernel.isFile() || disk == null || !disk.isFile()) {
            callback.onState("ملف نواة ATAN أو ملف القرص الدائم غير موجود.");
            return false;
        }
        listener = callback;
        final long created;
        try {
            created = nativeCreate(kernel.getAbsolutePath(), disk.getAbsolutePath());
        } catch (RuntimeException | LinkageError error) {
            callback.onState("تعذر تهيئة محرك aNS: " + error.getMessage());
            return false;
        }
        if (created == 0L) {
            callback.onState("لم يتمكن محرك aNS من تجهيز منصة ARM64.");
            return false;
        }
        handle = created;
        callback.onState("تم تجهيز aNS وفتح قرص ATAN الدائم دون تغيير حجمه؛ بدء تنفيذ النواة التجريبي.");
        worker = new Thread(() -> {
            int result;
            try {
                result = nativeRun(created);
            } catch (RuntimeException | LinkageError error) {
                result = -1;
                Log.e(TAG, "aNS execution failed", error);
            }
            Listener current = listener;
            if (current != null) current.onExit(result);
        }, "atan-ans-cpu");
        worker.start();
        return true;
    }

    public void stop() {
        final long currentHandle;
        final Thread currentWorker;
        synchronized (this) {
            currentHandle = handle;
            currentWorker = worker;
            if (currentHandle == 0L) return;
            nativeRequestStop(currentHandle);
        }
        if (currentWorker != null && currentWorker != Thread.currentThread()) {
            try {
                currentWorker.join();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        synchronized (this) {
            if (handle == currentHandle) {
                nativeDestroy(currentHandle);
                handle = 0L;
                worker = null;
                Listener current = listener;
                listener = null;
                if (current != null) current.onState("تم إيقاف محرك aNS بأمان.");
            }
        }
    }

    @SuppressWarnings("unused")
    private void onNativeOutput(String line) {
        Listener current = listener;
        if (current != null && line != null) current.onOutput(line);
    }
}

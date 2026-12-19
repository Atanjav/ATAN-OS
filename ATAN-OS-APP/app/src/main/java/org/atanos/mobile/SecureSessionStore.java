package org.atanos.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypted local cache for the server session. The server remains the authority for roles. */
public final class SecureSessionStore {
    private static final String PREFS = "atan_secure_session";
    private static final String ALIAS = "atan_owner_session_key_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private SecureSessionStore() {}

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) store.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    public static void save(Context context, String token, String baseUrl, String username) throws Exception {
        if (token == null || token.isEmpty()) throw new IllegalArgumentException("جلسة الخادم فارغة");
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String data = Base64.encodeToString(encrypted, Base64.NO_WRAP);
        boolean saved = prefs(context).edit()
                .putString("iv", iv)
                .putString("token", data)
                .putString("base_url", baseUrl)
                .putString("username", username)
                .commit();
        if (!saved) throw new IllegalStateException("تعذر حفظ جلسة الملك المشفرة");
    }

    public static String loadToken(Context context) {
        try {
            SharedPreferences p = prefs(context);
            String iv = p.getString("iv", null);
            String data = p.getString("token", null);
            if (iv == null || data == null) return null;
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(),
                    new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception error) {
            clear(context);
            return null;
        }
    }

    public static String baseUrl(Context context, String fallback) {
        return prefs(context).getString("base_url", fallback);
    }

    public static String username(Context context) {
        return prefs(context).getString("username", "");
    }

    public static void clear(Context context) {
        prefs(context).edit().clear().commit();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}

package org.atanos.controlcenter;

import android.content.Context;
import android.security.KeyPairGeneratorSpec;

import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Date;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

/** Persistent self-signed TLS identity protected by Android Keystore. */
final class AtanTlsIdentity {
    private static final String KEY_ALIAS = "atan-central-server-tls-v1";

    private AtanTlsIdentity() {}

    private static KeyStore loadStore(Context context) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(KEY_ALIAS)) {
            long now = System.currentTimeMillis();
            KeyPairGeneratorSpec spec = new KeyPairGeneratorSpec.Builder(context)
                    .setAlias(KEY_ALIAS)
                    .setSubject(new X500Principal("CN=ATAN Central Server"))
                    .setSerialNumber(BigInteger.valueOf(2026121601L))
                    .setStartDate(new Date(now - 86400000L))
                    .setEndDate(new Date(now + 10L * 365L * 86400000L))
                    .setKeySize(2048)
                    .build();
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
            generator.initialize(spec);
            generator.generateKeyPair();
        }
        return store;
    }

    static SSLContext serverContext(Context context) throws Exception {
        KeyStore store = loadStore(context);
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, null);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(managers.getKeyManagers(), null, new SecureRandom());
        return ssl;
    }

    static X509Certificate certificate(Context context) throws Exception {
        return (X509Certificate) loadStore(context).getCertificate(KEY_ALIAS);
    }

    static String fingerprint(Context context) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate(context).getEncoded());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < digest.length; i++) {
            if (i > 0) out.append(':');
            out.append(String.format(java.util.Locale.US, "%02X", digest[i] & 0xff));
        }
        return out.toString();
    }

    static SSLContext pinnedClientContext(Context context) throws Exception {
        final X509Certificate trusted = certificate(context);
        X509TrustManager trust = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                throw new CertificateException("Client certificates are not used by the local health probe");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                    throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing server certificate");
                try {
                    if (!MessageDigest.isEqual(trusted.getEncoded(), chain[0].getEncoded())) {
                        throw new CertificateException("ATAN server certificate fingerprint mismatch");
                    }
                } catch (CertificateException e) {
                    throw e;
                } catch (Exception e) {
                    throw new CertificateException("Unable to verify ATAN server certificate", e);
                }
            }
            @Override public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[]{trusted};
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{trust}, new SecureRandom());
        return ssl;
    }
}

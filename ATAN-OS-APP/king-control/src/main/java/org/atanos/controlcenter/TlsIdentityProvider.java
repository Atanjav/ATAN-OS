package org.atanos.controlcenter;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.util.Base64;

import java.security.cert.X509Certificate;

/** Shares only the public TLS certificate with same-signature ATAN apps. */
public final class TlsIdentityProvider extends ContentProvider {
    public static final String AUTHORITY = "org.atanos.controlcenter.tls";

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                 String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(new String[]{"certificate_der_base64", "sha256"});
        try {
            X509Certificate certificate = AtanTlsIdentity.certificate(getContext());
            cursor.addRow(new Object[]{
                    Base64.encodeToString(certificate.getEncoded(), Base64.NO_WRAP),
                    AtanTlsIdentity.fingerprint(getContext())
            });
        } catch (Exception error) {
            android.util.Log.e("ATAN_TLS", "Could not export public TLS certificate", error);
        }
        return cursor;
    }

    @Override public String getType(Uri uri) { return "vnd.android.cursor.item/vnd.atan.tls-certificate"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("read only"); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("read only"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("read only"); }
}

package org.atanos.so;

import org.junit.Test;

import static org.junit.Assert.*;

public final class UserRolePolicyTest {
    @Test public void acceptsOnlyExactUserRole() {
        assertTrue(UserRolePolicy.isOrdinaryUser("user"));
        assertFalse(UserRolePolicy.isOrdinaryUser("owner"));
        assertFalse(UserRolePolicy.isOrdinaryUser("USER"));
        assertFalse(UserRolePolicy.isOrdinaryUser(null));
        assertFalse(UserRolePolicy.isOrdinaryUser(""));
    }

    @Test public void normalizesTrustedSha256Fingerprints() {
        String raw = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:"
                + "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99";
        assertEquals("aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899",
                UserRolePolicy.normalizeFingerprint(raw));
        assertEquals("", UserRolePolicy.normalizeFingerprint(""));
    }

    @Test public void rejectsInvalidSha256Fingerprints() {
        assertFingerprintRejected("AA:BB");
        assertFingerprintRejected("z".repeat(64));
    }

    private static void assertFingerprintRejected(String value) {
        try {
            UserRolePolicy.normalizeFingerprint(value);
            fail("Expected fingerprint to be rejected");
        } catch (SecurityException expected) {
            // Expected: malformed fingerprint.
        }
    }

    @Test public void acceptsHttpsLocalAndLanEndpoints() throws Exception {
        UserRolePolicy.validateServerBase("https://127.0.0.1:18765");
        UserRolePolicy.validateServerBase("https://192.168.1.20:18765");
    }

    @Test public void rejectsCleartextAndNonServerUrls() {
        assertRejected("http://127.0.0.1:18765");
        assertRejected("https://");
        assertRejected("https://user:password@example.com");
        assertRejected("https://example.com/api");
        assertRejected("https://example.com/?token=secret");
        assertRejected("https://example.com/#fragment");
    }

    private static void assertRejected(String value) {
        try {
            UserRolePolicy.validateServerBase(value);
            fail("Expected URL to be rejected: " + value);
        } catch (Exception expected) {
            // Expected: malformed or violates the HTTPS endpoint policy.
        }
    }
}

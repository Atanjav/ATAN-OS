package org.atanos.so;

import java.net.URL;
import java.util.Locale;

/** Platform-independent checks for the ordinary-user client boundary. */
final class UserRolePolicy {
    private UserRolePolicy() {}

    static boolean isOrdinaryUser(String role) {
        return "user".equals(role);
    }

    static String normalizeFingerprint(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String normalized = value.trim()
                .replace("SHA-256:", "")
                .replace("SHA256:", "")
                .replace(":", "")
                .replace(" ", "")
                .toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new SecurityException("بصمة SHA-256 يجب أن تحتوي 64 خانة hex.");
        }
        return normalized;
    }

    static void validateServerBase(String value) throws Exception {
        if (value == null || value.trim().isEmpty()) {
            throw new SecurityException("عنوان الخادم مطلوب.");
        }
        URL parsed = new URL(value.trim());
        if (!"https".equalsIgnoreCase(parsed.getProtocol()) || parsed.getHost().isEmpty()) {
            throw new SecurityException("يُسمح بعنوان HTTPS صالح فقط.");
        }
        if (parsed.getUserInfo() != null || parsed.getQuery() != null || parsed.getRef() != null
                || (parsed.getPath() != null && !parsed.getPath().isEmpty()
                    && !"/".equals(parsed.getPath()))) {
            throw new SecurityException("عنوان الخادم يحتوي مكونات غير مسموحة.");
        }
        if (parsed.getPort() == 0 || parsed.getPort() > 65535) {
            throw new SecurityException("منفذ الخادم غير صالح.");
        }
    }
}

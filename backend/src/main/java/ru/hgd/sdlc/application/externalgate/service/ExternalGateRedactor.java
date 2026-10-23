package ru.hgd.sdlc.application.externalgate.service;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Редактирование секретов ДО записи в журнал exchange: заголовки авторизации,
 * callback-токены и crumb никогда не попадают в БД. Идемпотентные маркеры,
 * исходный byte count и флаг усечения сохраняются рядом в сервисе журнала.
 */
public final class ExternalGateRedactor {
    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization",
            "cookie",
            "set-cookie",
            "x-hgsdlc-callback-token",
            "jenkins-crumb",
            "private-token",
            "crumb");

    private static final String REDACTED = "<redacted>";

    private ExternalGateRedactor() {
    }

    public static Map<String, String> redactHeaders(Map<String, String> headers) {
        if (headers == null) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        headers.forEach((name, value) -> result.put(name,
                SENSITIVE_HEADERS.contains(name.toLowerCase()) ? REDACTED : value));
        return result;
    }

    // Credential-подобные ключи в JSON-телах: секретное значение редактируется
    // до записи в exchange-журнал и step-summary
    private static final java.util.regex.Pattern JSON_SECRET_KEY = java.util.regex.Pattern.compile(
            "(?i)(\"(?:api_token|secret_value|token|password|passwd|webhook_secret|client_secret|access_token|refresh_token)\""
                    + "\\s*:\\s*\")[^\"]{4,}\"");

    // Заголовочная форма внутри текста тела: "Authorization: <creds>" (Jenkins-логи)
    private static final java.util.regex.Pattern HEADER_IN_BODY = java.util.regex.Pattern.compile(
                        "(?im)^((?:authorization|jenkins-crumb|private-token|cookie|x-hgsdlc-callback-token)\s*:\s*).+$");

    public static String redactBody(String body) {
        if (body == null) {
            return null;
        }
        String redacted = body
                .replaceAll("(?i)(HGSDLC_CALLBACK_TOKEN=)[^&\\s]+", "$1" + REDACTED)
                .replaceAll("(?i)(\"HGSDLC_CALLBACK_TOKEN\"\\s*:\\s*\")[^\"]+\"", "$1" + REDACTED + "\"");
        redacted = JSON_SECRET_KEY.matcher(redacted).replaceAll("$1" + REDACTED + "\"");
        // Секретные заголовки, процитированные в теле (Jenkins-лог дублирует заголовки запроса):
        // "Authorization: Bearer X", "Jenkins-Crumb: X" и т.п.
        redacted = HEADER_IN_BODY.matcher(redacted).replaceAll("$1" + REDACTED);
        return redacted;
    }

    public static String cap(String value, int maxBytes) {
        byte[] bytes = value == null ? new byte[0] : value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return value;
        }
        // Метаданные усечения по контракту журнала: исходный размер + sha256
        // полного тела. Маркер резервирует место внутри лимита — итог строго ≤ maxBytes
        String marker = "…[truncated original_bytes=" + bytes.length
                + " sha256=" + sha256Hex(value) + "]";
        int markerBytes = marker.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int bodyBytes = Math.max(0, maxBytes - markerBytes);
        return new String(bytes, 0, bodyBytes, java.nio.charset.StandardCharsets.UTF_8) + marker;
    }

    public static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String randomToken() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

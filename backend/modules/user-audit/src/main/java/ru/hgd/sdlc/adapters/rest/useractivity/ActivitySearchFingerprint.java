package ru.hgd.sdlc.adapters.rest.useractivity;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Отпечаток поисковой строки для журнала действий: одинаковые запросы поиска дают одинаковый
 * отпечаток, а сам текст из журнала не восстановить. В журнале строка поиска хранится только
 * длиной: в ней ищут и секреты. Отпечаток — не открытый хеш текста, а HMAC с ключом, которого
 * в журнале и в выгрузке нет: короткую строку нельзя перебрать по словарю известных паролей.
 * Ключ случаен и живёт один процесс: отпечатки сравнимы только внутри него.
 */
final class ActivitySearchFingerprint {

    /** Первые 8 байтов вывода (16 шестнадцатеричных знаков): хватает, чтобы отличать строки поиска. */
    private static final int BYTES = 8;

    private final byte[] key;

    private ActivitySearchFingerprint() {
        key = new byte[32];
        new SecureRandom().nextBytes(key);
    }

    /** Отпечаток со случайным ключом процесса. */
    static ActivitySearchFingerprint processLocal() {
        return new ActivitySearchFingerprint();
    }

    /** Отпечаток строки — 16 шестнадцатеричных знаков HMAC-SHA-256. */
    String of(String text) {
        return HexFormat.of().formatHex(hmac(key, text), 0, BYTES);
    }

    private static byte[] hmac(byte[] key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException unavailable) {
            // HmacSHA256 есть в любой JDK; сюда приходят только ключи неподдерживаемой длины
            throw new IllegalStateException("HmacSHA256 is unavailable", unavailable);
        }
    }
}

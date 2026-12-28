package ru.hgd.sdlc.application.useractivity.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Отпечаток значения для журнала действий: усечённый HMAC-SHA-256 с ключом процесса. Значение
 * не восстанавливается и не подбирается словарём по журналу или архиву: без ключа перебор возможных
 * значений ничего не подтверждает — в отличие от простого дайджеста, который перебирается и по записи.
 * Ключ случаен и живёт один процесс: отпечатки сравнимы только внутри экземпляра до его перезапуска.
 */
public final class JournalFingerprint {

    private static final JournalFingerprint PROCESS_LOCAL = new JournalFingerprint();

    private final byte[] key;

    private JournalFingerprint() {
        key = new byte[32];
        new SecureRandom().nextBytes(key);
    }

    /** Отпечатки процесса: ключ один на процесс, иначе отпечатки не сравнить и внутри экземпляра. */
    public static JournalFingerprint processLocal() {
        return PROCESS_LOCAL;
    }

    /**
     * Отпечаток значения — первые {@code hexChars} шестнадцатеричных знаков HMAC. Назначение
     * ({@code purpose}) отличает отпечатки одних и тех же знаков у разных видов значений.
     */
    public String hex(String purpose, String value, int hexChars) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(purpose.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal()).substring(0, Math.max(0, Math.min(hexChars, 64)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }
}

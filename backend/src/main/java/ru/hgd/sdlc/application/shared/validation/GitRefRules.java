package ru.hgd.sdlc.application.shared.validation;

import ru.hgd.sdlc.domain.shared.ValidationViolation.Location;

/**
 * Общие правила Git-ссылок для веток (target/work/override/default branch):
 * длина до 255 (колонки runs/run_schedules/run_repositories), без U+0000 и
 * подмножество правил {@code git check-ref-format}. Значение по умолчанию
 * {@code main} валидно; отклонённое значение в сообщение не подставляется.
 */
public final class GitRefRules {
    public static final int BRANCH_MAX = 255;

    private GitRefRules() {
    }

    public static void branch(ViolationCollector collector, Location location, String path, String label, String value) {
        if (value == null) {
            return;
        }
        StorageConstraints.maxLength(collector, location, path, label, value, BRANCH_MAX);
        StorageConstraints.noNullCharacter(collector, location, path, label, value);
        String reason = invalidReason(value);
        if (reason != null) {
            StorageConstraints.invalidFormat(collector, location, path, label, reason);
        }
    }

    /** {@code null}, если ref валиден; иначе безопасная причина без отражения значения. */
    public static String invalidReason(String value) {
        if (value == null || value.isBlank()) {
            return "must not be blank";
        }
        if (value.startsWith("/") || value.endsWith("/")) {
            return "must not start or end with '/'";
        }
        if (value.endsWith(".lock")) {
            return "must not end with '.lock'";
        }
        if (value.contains("//")) {
            return "must not contain '//'";
        }
        if (value.contains("..")) {
            return "must not contain '..'";
        }
        if (value.contains("@{")) {
            return "must not contain '@{'";
        }
        if (value.equals("@")) {
            return "must not be '@'";
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= ' ' || c == 0x7f) {
                return "must not contain spaces or control characters";
            }
            if ("~^:?*[\\".indexOf(c) >= 0) {
                return "must not contain any of '~^:?*[\\'";
            }
        }
        for (String component : value.split("/")) {
            if (component.isEmpty() || component.startsWith(".")) {
                return "path components must not be empty or start with '.'";
            }
        }
        return null;
    }
}

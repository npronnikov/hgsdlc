package ru.hgd.sdlc.domain.shared.util;

import java.util.Locale;

public final class TextUtil {

    private TextUtil() {}

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Значение для записи в журнал приложения одной строкой: переводы строк и прочие управляющие
     * знаки заменяются их записью, чтобы введённое значение не вставляло в журнал свои строки.
     */
    public static String singleLine(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char sign = value.charAt(i);
            String replacement = escapedSign(sign);
            if (replacement == null) {
                if (out != null) {
                    out.append(sign);
                }
                continue;
            }
            if (out == null) {
                out = new StringBuilder(value.length() + 16).append(value, 0, i);
            }
            out.append(replacement);
        }
        return out == null ? value : out.toString();
    }

    private static String escapedSign(char sign) {
        return switch (sign) {
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            default -> Character.isISOControl(sign) || sign == '\u2028' || sign == '\u2029'
                    ? String.format("\\u%04X", (int) sign) : null;
        };
    }

    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }
}

package ru.hgd.sdlc.application.useractivity.model;

/**
 * Текст, который база хранит без потерь. PostgreSQL не хранит в текстовых колонках нулевой знак,
 * а одиночный суррогат (половина пары — например, после обрезания по длине колонки) при записи
 * в UTF-8 превращается в другой знак: хеш считался бы по одному тексту, а лежал бы другой. Поэтому
 * в каждой текстовой колонке события нулевой знак убирается, а одиночный суррогат заменяется
 * знаком замены.
 */
public final class UserActivityText {

    private static final char REPLACEMENT = '\uFFFD';

    private UserActivityText() {
    }

    /** Текст без знаков, которые база не хранит; null и пустой текст возвращаются как есть. */
    public static String storable(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        int first = firstUnstorable(value);
        if (first < 0) {
            return value;
        }
        StringBuilder text = new StringBuilder(value.length()).append(value, 0, first);
        for (int i = first; i < value.length(); i++) {
            char sign = value.charAt(i);
            if (sign == '\0') {
                continue;
            }
            if (Character.isHighSurrogate(sign) && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                text.append(sign).append(value.charAt(++i));
            } else if (Character.isSurrogate(sign)) {
                text.append(REPLACEMENT);
            } else {
                text.append(sign);
            }
        }
        return text.toString();
    }

    /** Позиция первого знака, который база не хранит как есть; -1 — текст уже хранимый. */
    private static int firstUnstorable(String value) {
        for (int i = 0; i < value.length(); i++) {
            char sign = value.charAt(i);
            if (sign == '\0') {
                return i;
            }
            if (Character.isHighSurrogate(sign) && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(sign)) {
                return i;
            }
        }
        return -1;
    }
}

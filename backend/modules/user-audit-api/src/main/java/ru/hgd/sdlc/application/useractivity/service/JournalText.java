package ru.hgd.sdlc.application.useractivity.service;

import java.util.regex.Pattern;

/**
 * Текст текстовой колонки события. В нём не бывает знаков, которых там быть не должно:
 * управляющих (база не хранит нулевой знак, а перевод строки вставляет в журнал свои строки)
 * и форматирующих (подмена направления письма вводит в заблуждение выгрузку), а также одиночных
 * суррогатов (база превращает их в «?», и хеш строки перестаёт сходиться с записанной).
 */
final class JournalText {

    private static final Pattern UNSAFE_SIGNS = Pattern.compile(
            "[\\p{Cc}\\p{Cf}\\u2028\\u2029]|[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])|(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]");

    private JournalText() {
    }

    /** Тот же текст без недопустимых знаков; {@code null} остаётся {@code null}. */
    static String clean(String value) {
        return value == null ? null : UNSAFE_SIGNS.matcher(value).replaceAll("");
    }

    /** Усечение до ширины колонки — не посреди пары суррогатов: иначе на конце останется одиночный суррогат. */
    static String cut(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        // последний знак колонки — верхний суррогат, пара стоит через границу
        return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
    }

    /** Адрес со схемой, за узлом которого есть путь, запрос или фрагмент: узел без пути остаётся как есть. */
    private static final Pattern ADDRESS = Pattern.compile(
            "([A-Za-z][A-Za-z0-9+.-]*://)(?:[^\\s/\"'<>?#@]*@)?([^\\s/\"'<>?#@]*)(?:[/?#][^\\s\"']*)+");
    private static final String PATH_REMOVED = "$1$2/\u2026";
    /** Данные пользователя в адресе — между схемой и узлом: логин с паролем либо один токен в их роли. */
    private static final Pattern USER_INFO = Pattern.compile("([A-Za-z][A-Za-z0-9+.-]*://)[^\\s/\"'<>?#@]*@");
    private static final String USER_INFO_REMOVED = "$1";

    /**
     * Текст ошибки без путей, запросов и фрагментов адресов: остаётся {@code схема://узел}. В пути
     * и запросе внешней системы бывают имя проекта, идентификатор задания и токен; узла достаточно,
     * чтобы назвать отказавший компонент. Данные пользователя перед узлом убираются из всякого
     * адреса со схемой — с путём и без: токен доступа в этой роли предъявляют узлы кода и вебхуки.
     */
    public static String withoutUrlPaths(String value) {
        if (value == null) {
            return null;
        }
        return ADDRESS.matcher(USER_INFO.matcher(value).replaceAll(USER_INFO_REMOVED)).replaceAll(PATH_REMOVED);
    }
}

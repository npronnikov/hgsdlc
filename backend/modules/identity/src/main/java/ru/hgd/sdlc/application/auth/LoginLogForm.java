package ru.hgd.sdlc.application.auth;

import java.util.regex.Pattern;

/**
 * Введённый логин в том виде, в каком его можно писать в журнал приложения. В поле логина по ошибке
 * оказывается пароль (автозаполнение) или текст с переводами строки, поэтому введённый текст
 * остаётся целиком, только если он называет учётную запись; иначе остаётся сокращённая форма,
 * которая зависит от поля пароля: заполненный пароль означает опечатку в логине — первая буква
 * и длина ({@code H•••• (7)}); пустый пароль означает, что пароль, скорее всего, ввели в поле
 * логина, — только диапазон длины ({@code [unrecognized login, 5-8 chars]}). Сам пароль сравнивается
 * с логином и больше никак не используется.
 */
final class LoginLogForm {

    /** Логин и пароль запроса совпали: в поле логина введён пароль. */
    static final String PASSWORD_MARKER = "[password typed as username]";

    private static final String HIDDEN = "••••";
    /** Границы диапазонов длины: точная длина возможного пароля наружу не попадает. */
    private static final int[] LENGTH_BOUNDS = {4, 8, 16, 32};
    /** Управляющие и форматирующие знаки, одиночные суррогаты: перевод строки не подделает запись журнала. */
    private static final Pattern UNSAFE_SIGNS = Pattern.compile(
            "[\\p{Cc}\\p{Cf}\\u2028\\u2029]|[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])|(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]");

    private LoginLogForm() {
    }

    /**
     * @param typedLogin    логин из запроса
     * @param typedPassword пароль того же запроса: только сравнивается с логином и показывает, заполнено ли поле
     * @param accountLogin  сохранённый логин учётной записи, которую называет введённый, — он и возвращается,
     *                      каким бы ни был введённый текст; null — учётной записи нет
     */
    static String safe(String typedLogin, String typedPassword, String accountLogin) {
        String login = typedLogin == null ? "" : UNSAFE_SIGNS.matcher(typedLogin).replaceAll("").strip();
        if (login.isEmpty()) {
            return "";
        }
        if (accountLogin != null && !accountLogin.isBlank()) {
            return UNSAFE_SIGNS.matcher(accountLogin).replaceAll("").strip();
        }
        String password = typedPassword == null ? "" : UNSAFE_SIGNS.matcher(typedPassword).replaceAll("").strip();
        if (!password.isEmpty() && login.equals(password)) {
            return PASSWORD_MARKER;
        }
        int length = login.codePointCount(0, login.length());
        if (!password.isEmpty()) {
            // у логина из одного знака первая буква и есть весь текст
            return (length == 1 ? HIDDEN : login.substring(0, login.offsetByCodePoints(0, 1)) + HIDDEN)
                    + " (" + length + ")";
        }
        return "[unrecognized login, " + lengthRange(length) + " chars]";
    }

    private static String lengthRange(int length) {
        int previous = 0;
        for (int bound : LENGTH_BOUNDS) {
            if (length <= bound) {
                return (previous + 1) + "-" + bound;
            }
            previous = bound;
        }
        return (previous + 1) + "+";
    }
}

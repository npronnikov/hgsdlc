package ru.hgd.sdlc.application.useractivity.service;

/**
 * Введённый логин неудачного входа в том виде, в каком его пишут журнал действий и журнал приложения.
 * В поле логина по ошибке оказывается пароль (автозаполнение), поэтому введённый текст хранится,
 * только если он называет учётную запись; иначе остаются первая буква и длина ({@code H•••• (7)}),
 * а если логин совпал с присланным паролем — отметка об этом.
 */
public final class AttemptedLogin {

    /** Логин и пароль запроса совпали: в поле логина введён пароль. */
    public static final String PASSWORD_MARKER = "[password typed as username]";

    private static final String HIDDEN = "••••";

    private AttemptedLogin() {
    }

    /**
     * @param typedLogin    логин из отклонённого запроса
     * @param typedPassword пароль того же запроса: только сравнивается с логином
     * @param accountExists есть ли учётная запись с таким логином
     */
    public static String journalForm(String typedLogin, String typedPassword, boolean accountExists) {
        String login = typedLogin == null ? "" : JournalText.clean(typedLogin).strip();
        if (login.isEmpty()) {
            return "";
        }
        String password = typedPassword == null ? "" : JournalText.clean(typedPassword).strip();
        if (!password.isEmpty() && login.equals(password)) {
            return PASSWORD_MARKER;
        }
        if (accountExists) {
            return login;
        }
        int length = login.codePointCount(0, login.length());
        // у логина из одного знака первая буква и есть весь текст
        return (length == 1 ? HIDDEN : login.substring(0, login.offsetByCodePoints(0, 1)) + HIDDEN) + " (" + length + ")";
    }
}

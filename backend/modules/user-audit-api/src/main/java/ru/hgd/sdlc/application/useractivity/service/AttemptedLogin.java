package ru.hgd.sdlc.application.useractivity.service;

/**
 * Введённый логин неудачного входа в том виде, в каком его пишут журнал действий и журнал приложения.
 * В поле логина по ошибке оказывается пароль (автозаполнение), поэтому введённый текст хранится,
 * только если он называет учётную запись. Логин без учётной записи хранится сокращённо, и сокращение
 * зависит от того, что пришло в поле пароля: заполненный пароль означает, что в поле логина —
 * опечатка в логине, и остаётся первая буква и длина ({@code H•••• (7)}); пустой пароль означает,
 * что пароль, скорее всего, ввели в поле логина, и остаётся только диапазон длины
 * ({@code [unrecognized login, 5-8 chars]}) — ни первой буквы, ни точной длины. Логин, совпавший
 * с паролем того же запроса, — отметка об этом; логин, называющий учётную запись, отметкой не бывает:
 * совпадение с паролем тогда — просто короткий пароль, равный собственному логину.
 */
public final class AttemptedLogin {

    /** Логин и пароль запроса совпали: в поле логина введён пароль. */
    public static final String PASSWORD_MARKER = "[password typed as username]";

    private static final String HIDDEN = "••••";
    /** Границы диапазонов длины: точная длина возможного пароля в журнал не попадает. */
    private static final int[] LENGTH_BOUNDS = {4, 8, 16, 32};

    private AttemptedLogin() {
    }

    /**
     * @param typedLogin    логин из отклонённого запроса
     * @param typedPassword пароль того же запроса: только сравнивается с логином
     * @param accountExists есть ли учётная запись с таким логином
     */
    public static String journalForm(String typedLogin, String typedPassword, boolean accountExists) {
        String login = JournalText.clean(typedLogin == null ? "" : typedLogin).strip();
        return journalForm(typedLogin, typedPassword, accountExists ? login : null);
    }

    /**
     * @param typedLogin    логин из отклонённого запроса
     * @param typedPassword пароль того же запроса: только сравнивается с логином и показывает, заполнено ли поле
     * @param accountLogin  сохранённый логин учётной записи, которую называет введённый, — он и пишется в журнал,
     *                      каким бы ни был введённый текст; null — учётной записи нет
     */
    public static String journalForm(String typedLogin, String typedPassword, String accountLogin) {
        String login = JournalText.clean(typedLogin == null ? "" : typedLogin).strip();
        if (login.isEmpty()) {
            return "";
        }
        if (accountLogin != null && !accountLogin.isBlank()) {
            return accountLogin.strip();
        }
        String password = JournalText.clean(typedPassword == null ? "" : typedPassword).strip();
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

    /** Введённый логин одной строкой без пробелов по краям — так его пишет событие, когда он называет учётную запись. */
    public static String typedForm(String typedLogin) {
        return JournalText.clean(typedLogin == null ? "" : typedLogin).strip();
    }

    /**
     * Чем введённый логин отличается от сохранённого, когда называет ту же учётную запись: регистром
     * ({@code case}), пробелами по краям ({@code whitespace}) или и тем и другим; null — совпадает.
     */
    public static String loginVariant(String typedLogin, String accountLogin) {
        String typed = typedForm(typedLogin);
        boolean whitespace = !typed.equals(JournalText.clean(typedLogin == null ? "" : typedLogin));
        boolean letterCase = !typed.equals(accountLogin);
        if (!whitespace && !letterCase) {
            return null;
        }
        return whitespace && letterCase ? "case+whitespace" : whitespace ? "whitespace" : "case";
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

package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AttemptedLoginTest {

    private static final String SECRET = "Hunter2!SuperSecret";

    @Test
    void loginWithoutAnAccountIsKeptAsItsFirstLetterAndLength() {
        // в поле логина по ошибке вводят пароль: текст без учётной записи в журнале не хранится
        assertThat(AttemptedLogin.journalForm(SECRET, "x", false)).isEqualTo("H•••• (19)");
        assertThat(AttemptedLogin.journalForm("missing-user", "wrong", false)).isEqualTo("m•••• (12)");
    }

    // заполнены оба поля и они различаются — в поле логина скорее опечатка в логине: остаётся первая буква и длина
    @Test
    void loginWithoutAnAccountNextToAFilledPasswordIsKeptAsItsFirstLetterAndLength() {
        assertThat(AttemptedLogin.journalForm(SECRET, "x", (String) null)).isEqualTo("H•••• (19)");
        assertThat(AttemptedLogin.journalForm("bo", "hunter2", (String) null)).isEqualTo("b•••• (2)");
    }

    // заполнено только поле логина — в нём, скорее всего, пароль: от пароля в журнале не остаётся ни буквы, ни длины
    @Test
    void loginWithoutAnAccountNextToAnEmptyPasswordIsKeptAsALengthRangeOnly() {
        assertThat(AttemptedLogin.journalForm("bob", null, (String) null)).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(AttemptedLogin.journalForm("bob", "", false)).isEqualTo("[unrecognized login, 1-4 chars]");
        assertThat(AttemptedLogin.journalForm(SECRET, "   ", (String) null)).isEqualTo("[unrecognized login, 17-32 chars]");
        assertThat(AttemptedLogin.journalForm("s".repeat(9), null, false)).isEqualTo("[unrecognized login, 9-16 chars]");
        assertThat(AttemptedLogin.journalForm("l".repeat(33), null, false)).isEqualTo("[unrecognized login, 33+ chars]");
        // ни первая буква, ни точная длина не угадываются
        assertThat(AttemptedLogin.journalForm(SECRET, null, false)).doesNotContain("H").doesNotContain("19")
                .doesNotContain("26");
    }

    @Test
    void loginEqualToThePasswordIsAMarker() {
        assertThat(AttemptedLogin.journalForm(SECRET, SECRET, false)).isEqualTo(AttemptedLogin.PASSWORD_MARKER);
        // пробелы по краям не делают их разными
        assertThat(AttemptedLogin.journalForm(SECRET, " " + SECRET + " ", false)).isEqualTo(AttemptedLogin.PASSWORD_MARKER);
        // рядом нет пароля — сравнивать не с чем: остаётся диапазон длины
        assertThat(AttemptedLogin.journalForm(SECRET, null, false)).isNotEqualTo(AttemptedLogin.PASSWORD_MARKER);
    }

    // логин называет учётную запись: совпадение с паролем — просто пароль, равный собственному логину
    @Test
    void loginOfAKnownAccountIsNeverThePasswordMarker() {
        assertThat(AttemptedLogin.journalForm("admin", "admin", "admin")).isEqualTo("admin");
        assertThat(AttemptedLogin.journalForm(" admin", "admin", "admin")).isEqualTo("admin");
        assertThat(AttemptedLogin.journalForm("Admin", "Admin", "admin")).isEqualTo("admin");
    }

    @Test
    void loginOfAnExistingAccountIsKept() {
        assertThat(AttemptedLogin.journalForm("bob", "wrong", true)).isEqualTo("bob");
        // пустой пароль — как у входа, отклонённого до службы
        assertThat(AttemptedLogin.journalForm("bob", null, true)).isEqualTo("bob");
        // варианту логина отвечает сохранённый логин учётной записи
        assertThat(AttemptedLogin.journalForm(" Bob ", "wrong", "bob")).isEqualTo("bob");
    }

    @Test
    void blankLoginStaysBlank() {
        assertThat(AttemptedLogin.journalForm(null, "x", false)).isEmpty();
        assertThat(AttemptedLogin.journalForm("   ", "", false)).isEmpty();
        assertThat(AttemptedLogin.journalForm("", "", false)).isEmpty();
        assertThat(AttemptedLogin.journalForm("  ", null, (String) null)).isEmpty();
    }

    @Test
    void controlSignsAreGoneBeforeTheLoginIsReduced() {
        // одной строкой — как user_id события
        assertThat(AttemptedLogin.journalForm("no\nbody\r\u0007", "x", false)).isEqualTo("n•••• (6)");
        assertThat(AttemptedLogin.journalForm("bo\ndy", "", false)).isEqualTo("[unrecognized login, 1-4 chars]");
    }

    @Test
    void oneLetterLoginDoesNotShowItsOnlyLetter() {
        assertThat(AttemptedLogin.journalForm("x", "wrong", false)).isEqualTo("•••• (1)");
        assertThat(AttemptedLogin.journalForm("x", null, false)).isEqualTo("[unrecognized login, 1-4 chars]");
    }

    @Test
    void lengthCountsCharactersNotHalvesOfSurrogatePairs() {
        // знак вне BMP занимает два char
        assertThat(AttemptedLogin.journalForm("\uD83D\uDE00ab", "x", false)).isEqualTo("\uD83D\uDE00•••• (3)");
        assertThat(AttemptedLogin.journalForm("\uD83D\uDE00ab", null, false)).isEqualTo("[unrecognized login, 1-4 chars]");
    }

    @Test
    void typedFormIsTheLoginOnASingleLineWithoutEdgeSpaces() {
        assertThat(AttemptedLogin.typedForm("  Ad\nmin ")).isEqualTo("Admin");
        assertThat(AttemptedLogin.typedForm(null)).isEmpty();
    }

    @Test
    void loginVariantTellsHowTheTypedLoginDiffersFromTheStoredOne() {
        assertThat(AttemptedLogin.loginVariant("admin", "admin")).isNull();
        assertThat(AttemptedLogin.loginVariant("Admin", "admin")).isEqualTo("case");
        assertThat(AttemptedLogin.loginVariant(" admin ", "admin")).isEqualTo("whitespace");
        assertThat(AttemptedLogin.loginVariant(" Admin", "admin")).isEqualTo("case+whitespace");
    }
}

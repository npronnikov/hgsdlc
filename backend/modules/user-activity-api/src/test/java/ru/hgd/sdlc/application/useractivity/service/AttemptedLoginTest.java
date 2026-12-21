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

    @Test
    void loginEqualToThePasswordIsAMarker() {
        assertThat(AttemptedLogin.journalForm(SECRET, SECRET, false)).isEqualTo(AttemptedLogin.PASSWORD_MARKER);
        // пробелы по краям не делают их разными
        assertThat(AttemptedLogin.journalForm(SECRET, " " + SECRET + " ", false)).isEqualTo(AttemptedLogin.PASSWORD_MARKER);
    }

    @Test
    void loginOfAnExistingAccountIsKept() {
        assertThat(AttemptedLogin.journalForm("bob", "wrong", true)).isEqualTo("bob");
        // пустой пароль — как у входа, отклонённого до службы
        assertThat(AttemptedLogin.journalForm("bob", null, true)).isEqualTo("bob");
    }

    @Test
    void blankLoginStaysBlank() {
        assertThat(AttemptedLogin.journalForm(null, "x", false)).isEmpty();
        assertThat(AttemptedLogin.journalForm("   ", "", false)).isEmpty();
        assertThat(AttemptedLogin.journalForm("", "", false)).isEmpty();
    }

    @Test
    void controlSignsAreGoneBeforeTheLoginIsReduced() {
        // одной строкой — как user_id события
        assertThat(AttemptedLogin.journalForm("no\nbody\r\u0007", "x", false)).isEqualTo("n•••• (6)");
    }

    @Test
    void oneLetterLoginDoesNotShowItsOnlyLetter() {
        assertThat(AttemptedLogin.journalForm("x", "wrong", false)).isEqualTo("•••• (1)");
    }

    @Test
    void lengthCountsCharactersNotHalvesOfSurrogatePairs() {
        // знак вне BMP занимает два char
        assertThat(AttemptedLogin.journalForm("\uD83D\uDE00ab", "x", false)).isEqualTo("\uD83D\uDE00•••• (3)");
    }
}

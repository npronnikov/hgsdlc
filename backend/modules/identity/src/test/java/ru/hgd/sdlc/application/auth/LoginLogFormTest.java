package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class LoginLogFormTest {

    @Test
    void loginNamingAnAccountIsWrittenAsTheStoredOne() {
        assertThat(LoginLogForm.safe("admin", "secret", "admin")).isEqualTo("admin");
        assertThat(LoginLogForm.safe(" Admin ", "", "admin")).isEqualTo("admin");
    }

    @Test
    void passwordTypedIntoTheLoginFieldIsNeverWritten() {
        // поле пароля пустое: в поле логина, скорее всего, пароль — остаётся только диапазон длины
        assertThat(LoginLogForm.safe("S3cret-pass", "", null))
                .isEqualTo("[unrecognized login, 9-16 chars]").doesNotContain("S3cret");
        // пароль заполнен и совпал с логином — явная отметка
        assertThat(LoginLogForm.safe("S3cret-pass", "S3cret-pass", null)).isEqualTo(LoginLogForm.PASSWORD_MARKER);
    }

    @Test
    void unknownLoginKeepsTheFirstLetterAndLengthOnly() {
        assertThat(LoginLogForm.safe("nobody", "wrong-password", null)).isEqualTo("n•••• (6)").doesNotContain("obody");
        assertThat(LoginLogForm.safe("x", "wrong-password", null)).isEqualTo("•••• (1)");
    }

    @Test
    void unknownLoginWithoutPasswordKeepsTheLengthRangeOnly() {
        assertThat(LoginLogForm.safe("abcdefgh", "", null)).isEqualTo("[unrecognized login, 5-8 chars]");
        assertThat(LoginLogForm.safe("a".repeat(17), "", null)).isEqualTo("[unrecognized login, 17-32 chars]");
        assertThat(LoginLogForm.safe("a".repeat(33), "", null)).isEqualTo("[unrecognized login, 33+ chars]");
        assertThat(LoginLogForm.safe("a".repeat(40), "", null)).doesNotContain("aaaa");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\n", "\r\n"})
    void emptyLoginIsWrittenAsNothing(String typedLogin) {
        assertThat(LoginLogForm.safe(typedLogin, "secret", null)).isEmpty();
    }

    @Test
    void lineBreaksAndControlSignsDoNotSurvive() {
        String safe = LoginLogForm.safe("evil\nFORGED admin=true", "", null);
        assertThat(safe).isEqualTo("[unrecognized login, 17-32 chars]").doesNotContain("\n").doesNotContain("FORGED");
        // известная учётная запись с переводом строки в сохранённом логине тоже пишётся одной строкой
        assertThat(LoginLogForm.safe("admin", "x", "ad\nmin")).isEqualTo("admin");
        // логин с переводом строки, называющий запись с чистым логином
        assertThat(LoginLogForm.safe("ad\nmin", "x", "admin")).isEqualTo("admin");
    }

    @Test
    void loneSurrogateIsRemoved() {
        String typed = "ab\uD800cd";
        assertThat(LoginLogForm.safe(typed, "", null)).isEqualTo("[unrecognized login, 1-4 chars]");
    }
}

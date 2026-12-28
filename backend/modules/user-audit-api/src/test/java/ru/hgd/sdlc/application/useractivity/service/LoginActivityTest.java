package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

/** Отклонённый вход по паролю и выход: событие собирается из факта службы входа, пароля в нём нет. */
class LoginActivityTest {

    private static final UUID SESSION = UUID.fromString("22222222-2222-2222-2222-222222222222");

    // логин без учётной записи приходит уже сокращённым — в сведениях он тот же; код отказа — код причины
    @Test
    void failedLoginCarriesTheReasonAsItsCodeAndTheStoredLogin() {
        UserActivityRecord failed = LoginActivity.failed("n•••• (8)", "user_not_found");

        assertThat(failed.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(failed.getAction()).isEqualTo(AuthActivity.LOGIN);
        assertThat(failed.getUserId()).isEqualTo("n•••• (8)");
        assertThat(failed.getDisplayName()).isNull();
        assertThat(failed.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(failed.getErrorCode()).isEqualTo("user_not_found");
        assertThat(failed.getEntityType()).isNull();
        assertThat(failed.getDetails()).containsOnly(
                entry("reason", "user_not_found"), entry("attempted_username", "n•••• (8)"));
    }

    @Test
    void failedLoginOfAAccountNamesTheStoredLoginAndThePreciseReason() {
        UserActivityRecord failed = LoginActivity.failed("admin", "wrong_password");

        assertThat(failed.getUserId()).isEqualTo("admin");
        assertThat(failed.getErrorCode()).isEqualTo("wrong_password");
        assertThat(failed.getDetails()).containsOnly(entry("reason", "wrong_password"), entry("attempted_username", "admin"));
    }

    @Test
    void logoutNamesTheClosedSession() {
        UserActivityRecord logout = LogoutActivity.closed("admin", "User admin", SESSION);

        assertThat(logout.getType()).isEqualTo(UserActivityType.LOGOUT);
        assertThat(logout.getAction()).isEqualTo(AuthActivity.LOGOUT);
        assertThat(logout.getUserId()).isEqualTo("admin");
        assertThat(logout.getDisplayName()).isEqualTo("User admin");
        assertThat(logout.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(logout.getEntityType()).isEqualTo("auth_session");
        assertThat(logout.getEntityId()).isEqualTo(SESSION.toString());
        assertThat(logout.getDetails()).isNull();
    }
}

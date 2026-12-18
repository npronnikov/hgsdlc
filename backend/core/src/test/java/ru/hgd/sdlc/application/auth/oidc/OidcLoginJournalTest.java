package ru.hgd.sdlc.application.auth.oidc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class OidcLoginJournalTest {

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final OidcLoginJournal journal = new OidcLoginJournal(recorder);

    private static User user() {
        return User.builder().id(UUID.randomUUID()).username("oidc-user").displayName("Oidc User")
                .enabled(true).createdAt(Instant.now()).build();
    }

    private static Jwt token(String value, Instant expiresAt) {
        return new Jwt(value, Instant.now().minusSeconds(60), expiresAt, Map.of("alg", "RS256"), Map.of("sub", "s"));
    }

    @Test
    void sameTokenIsOneLoginUntilItExpires() {
        User user = user();
        Instant expiresAt = Instant.now().plusSeconds(600);
        String value = "header-" + UUID.randomUUID() + ".payload.signature";

        journal.loggedIn(user, token(value, expiresAt));
        journal.loggedIn(user, token(value, expiresAt));
        // другой токен того же человека — новый вход
        journal.loggedIn(user, token("header-" + UUID.randomUUID() + ".payload.signature", expiresAt));
        // срок истёк, токен предъявляют снова — журнал узнаёт об этом
        journal.loggedIn(user, token(value, Instant.now().minusSeconds(1)));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).record(events.capture());
        assertThat(events.getAllValues()).allSatisfy(event -> {
            assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN);
            assertThat(event.getAction()).isEqualTo("auth.login");
            assertThat(event.getUserId()).isEqualTo("oidc-user");
            assertThat(event.getDisplayName()).isEqualTo("Oidc User");
        });
        assertThat(events.getAllValues().get(0).getDetails()).containsEntry("token_expires_at", expiresAt.toString());
        // сам токен в событии нет
        assertThat(events.getAllValues().toString()).doesNotContain("payload.signature");
    }
}

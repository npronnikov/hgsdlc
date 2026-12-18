package ru.hgd.sdlc.adapters.persistence.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkerSessionAuthenticatorTest {
    private static final String LOOKUP = "SELECT public.hgsdlc_worker_session_user(?)";
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final WorkerSessionAuthenticator authenticator = new WorkerSessionAuthenticator(jdbc, users);

    @Test
    void exactSessionResolvesThroughTheRestrictedFunction() {
        String bearer = UUID.randomUUID().toString();
        UUID userId = UUID.randomUUID();
        User user = User.builder().id(userId).username("operator").build();
        when(jdbc.queryForObject(LOOKUP, UUID.class, bearer)).thenReturn(userId);
        when(users.findById(userId)).thenReturn(Optional.of(user));

        assertThat(authenticator.authenticate(bearer)).isSameAs(user);
        assertThat(authenticator.authenticate(" " + bearer)).isNull();
    }

    @Test
    void missingOrUnrecognizedSessionDoesNotLoadAUser() {
        assertThat(authenticator.authenticate(null)).isNull();
        assertThat(authenticator.authenticate(" ")).isNull();
        verifyNoInteractions(jdbc);

        assertThat(authenticator.authenticate(UUID.randomUUID().toString())).isNull();
        verifyNoInteractions(users);
    }
}

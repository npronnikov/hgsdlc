package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication.Rejection;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Проверка ключа называет причину отказа: по ней журнал отличает подбор от отозванного ключа. */
class IdentityAuthenticationApiKeyTest {

    private static final String PREFIX = "ab12cd34";
    private static final String TOKEN = IdentityAuthentication.TOKEN_PREFIX + PREFIX + "5678";

    private final ApiKeyRepository repository = mock(ApiKeyRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);

    @Test
    void validKeyIsAuthenticated() {
        ApiKeyEntity stored = key(null, Instant.now().plusSeconds(60));
        when(repository.findByKeyPrefix(PREFIX)).thenReturn(Optional.of(stored));
        when(encoder.matches(TOKEN, "hash")).thenReturn(true);

        ApiKeyAuthentication result = IdentityAuthentication.checkApiKey(repository, encoder, TOKEN);

        assertThat(result.authenticated()).isTrue();
        assertThat(result.key()).isSameAs(stored);
        assertThat(result.rejection()).isNull();
        assertThat(IdentityAuthentication.authenticateApiKey(repository, encoder, TOKEN)).containsSame(stored);
    }

    @Test
    void valueWithoutThePrefixOrWithAShortPrefixIsMalformed() {
        assertThat(IdentityAuthentication.checkApiKey(repository, encoder, null).rejection()).isEqualTo(Rejection.MALFORMED);
        assertThat(IdentityAuthentication.checkApiKey(repository, encoder, "not-a-key").rejection()).isEqualTo(Rejection.MALFORMED);
        assertThat(IdentityAuthentication.checkApiKey(repository, encoder, IdentityAuthentication.TOKEN_PREFIX + "short").rejection())
                .isEqualTo(Rejection.MALFORMED);
        verify(repository, never()).findByKeyPrefix(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void unknownPrefixIsUnknown() {
        when(repository.findByKeyPrefix(PREFIX)).thenReturn(Optional.empty());

        ApiKeyAuthentication result = IdentityAuthentication.checkApiKey(repository, encoder, TOKEN);

        assertThat(result.rejection()).isEqualTo(Rejection.UNKNOWN);
        assertThat(result.key()).isNull();
        assertThat(IdentityAuthentication.authenticateApiKey(repository, encoder, TOKEN)).isEmpty();
        verify(encoder, never()).matches(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void revokedAndExpiredKeysAreInactiveAndNamed() {
        ApiKeyEntity revoked = key(null, Instant.now().plusSeconds(60));
        revoked.revoke(Instant.now());
        ApiKeyEntity expired = key(null, Instant.now().minusSeconds(60));
        when(repository.findByKeyPrefix(PREFIX)).thenReturn(Optional.of(revoked), Optional.of(expired));

        ApiKeyAuthentication first = IdentityAuthentication.checkApiKey(repository, encoder, TOKEN);
        ApiKeyAuthentication second = IdentityAuthentication.checkApiKey(repository, encoder, TOKEN);

        assertThat(first.rejection()).isEqualTo(Rejection.INACTIVE);
        assertThat(first.key()).isSameAs(revoked);
        assertThat(second.rejection()).isEqualTo(Rejection.INACTIVE);
        assertThat(second.key()).isSameAs(expired);
        verify(encoder, never()).matches(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void storedPrefixWithAnotherSecretIsAMismatch() {
        ApiKeyEntity stored = key(null, Instant.now().plusSeconds(60));
        when(repository.findByKeyPrefix(PREFIX)).thenReturn(Optional.of(stored));
        when(encoder.matches(TOKEN, "hash")).thenReturn(false);

        ApiKeyAuthentication result = IdentityAuthentication.checkApiKey(repository, encoder, TOKEN);

        assertThat(result.rejection()).isEqualTo(Rejection.MISMATCH);
        assertThat(result.key()).isSameAs(stored);
    }

    @Test
    void keyAttachedToARejectionIsNeverAccepted() {
        ApiKeyEntity revoked = key(null, Instant.now().plusSeconds(60));
        revoked.revoke(Instant.now());
        ApiKeyEntity forged = key(null, Instant.now().plusSeconds(60));
        when(repository.findByKeyPrefix(PREFIX)).thenReturn(Optional.of(revoked), Optional.of(forged));

        // ключ приложен к отказу, чтобы журнал его назвал, — но проверку он не прошёл
        assertThat(IdentityAuthentication.authenticateApiKey(repository, encoder, TOKEN)).isEmpty();
        assertThat(IdentityAuthentication.authenticateApiKey(repository, encoder, TOKEN)).isEmpty();
        assertThat(IdentityAuthentication.checkApiKey(repository, encoder, TOKEN).authenticated()).isFalse();
    }

    private static ApiKeyEntity key(UUID id, Instant expiresAt) {
        return new ApiKeyEntity(id == null ? UUID.randomUUID() : id, "ci", PREFIX, "hash", expiresAt,
                Instant.now(), "admin", Set.of());
    }
}

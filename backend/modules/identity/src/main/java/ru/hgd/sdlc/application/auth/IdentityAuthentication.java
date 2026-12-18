package ru.hgd.sdlc.application.auth;

import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Optional;

/** Common credential verification used by the command and read-only identity services. */
final class IdentityAuthentication {
    static final String TOKEN_PREFIX = "hgd_";
    static final int PREFIX_HEX_LENGTH = 8;

    private IdentityAuthentication() {
    }

    static User authenticateSession(AuthSessionRepository repository, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        AuthSession session = repository.findByTokenWithUser(token).orElse(null);
        if (session == null || session.getExpiresAt().isBefore(Instant.now())) {
            return null;
        }
        return session.getUser();
    }

    static Optional<ApiKeyEntity> authenticateApiKey(ApiKeyRepository repository, PasswordEncoder passwordEncoder,
                                                     String rawToken) {
        if (rawToken == null || !rawToken.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        String hexPart = rawToken.substring(TOKEN_PREFIX.length());
        if (hexPart.length() < PREFIX_HEX_LENGTH) {
            return Optional.empty();
        }
        String prefix = hexPart.substring(0, PREFIX_HEX_LENGTH);
        return repository.findByKeyPrefix(prefix)
                .filter(entity -> entity.isActive(Instant.now()))
                .filter(entity -> passwordEncoder.matches(rawToken, entity.getKeyHash()));
    }
}

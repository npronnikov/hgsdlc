package ru.hgd.sdlc.application.auth;

import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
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
    static final String TOKEN_PREFIX = ApiKeyAuthentication.TOKEN_PREFIX;
    static final int PREFIX_HEX_LENGTH = ApiKeyAuthentication.PREFIX_HEX_LENGTH;

    private IdentityAuthentication() {
    }

    static User authenticateSession(AuthSessionRepository repository, String token) {
        AuthSession session = session(repository, token);
        return session == null ? null : session.getUser();
    }

    /** Действующая сессия токена: пользователь и идентификатор сессии; null — токен не аутентифицирован. */
    static AuthSession session(AuthSessionRepository repository, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        AuthSession session = repository.findByTokenWithUser(token).orElse(null);
        if (session == null || session.getExpiresAt().isBefore(Instant.now())) {
            return null;
        }
        return session;
    }

    static Optional<ApiKeyEntity> authenticateApiKey(ApiKeyRepository repository, PasswordEncoder passwordEncoder, UserIdentityQueries users,
                                                     String rawToken) {
        return accepted(checkApiKey(repository, passwordEncoder, users, rawToken));
    }

    /** Ключ из итога проверки — только если проверка прошла; у отказа он приложен, чтобы назвать отозванный ключ. */
    static Optional<ApiKeyEntity> accepted(ApiKeyAuthentication result) {
        return result.authenticated() ? Optional.of(result.key()) : Optional.empty();
    }

    /** Проверка ключа с причиной отказа: подбор отличается от отозванного ключа. */
    static ApiKeyAuthentication checkApiKey(ApiKeyRepository repository, PasswordEncoder passwordEncoder, UserIdentityQueries users,
                                            String rawToken) {
        if (rawToken == null || !rawToken.startsWith(TOKEN_PREFIX)) {
            return ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.MALFORMED);
        }
        String hexPart = rawToken.substring(TOKEN_PREFIX.length());
        if (hexPart.length() < PREFIX_HEX_LENGTH) {
            return ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.MALFORMED);
        }
        String prefix = hexPart.substring(0, PREFIX_HEX_LENGTH);
        Optional<ApiKeyEntity> found = repository.findByKeyPrefix(prefix);
        if (found.isEmpty()) {
            return ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.UNKNOWN);
        }
        ApiKeyEntity entity = found.get();
        if (!entity.isActive(Instant.now())) {
            return ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.INACTIVE, entity);
        }
        if (!passwordEncoder.matches(rawToken, entity.getKeyHash())) {
            return ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.MISMATCH, entity);
        }
        if (entity.getActorUserId() == null) {
            return ApiKeyAuthentication.authenticated(entity);
        }
        // Keep the login as it was when the credential was checked, even if a later action changes it.
        var actor = users.findById(entity.getActorUserId()).filter(User::isEnabled);
        return actor.map(user -> ApiKeyAuthentication.authenticated(entity, user.getUsername()))
                .orElseGet(() -> ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.INACTIVE, entity));
    }
}

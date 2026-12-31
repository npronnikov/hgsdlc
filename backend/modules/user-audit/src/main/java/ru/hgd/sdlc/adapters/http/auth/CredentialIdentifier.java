package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;

/**
 * Чей запрос был отклонён раньше, чем его обработали: только актёр, которого установили фильтры
 * аутентификации этого же запроса. Базу не читает; предъявленная строка сессии, ключ и непроверенные
 * клеймы токена владельца не называют — такое событие анонимно.
 */
public final class CredentialIdentifier {

    /** Вход, который нёс запрос: актёр, его сессия и способ входа — как у события, записанного после аутентификации. */
    public record Identified(String userId, String displayName, String sessionId, String authMethod,
                             String onBehalfOf, AuthenticationEvents.ApiKey apiKey) {
        public Identified(String userId, String displayName, String sessionId, String authMethod, String onBehalfOf) {
            this(userId, displayName, sessionId, authMethod, onBehalfOf, null);
        }
    }

    /** Вход запроса, установленный его фильтрами аутентификации; empty — актёра у запроса нет. */
    public Optional<Identified> identify(HttpServletRequest request) {
        String method = AuthenticationTrace.method(request);
        if (method == null) {
            // след способа входа на запросе не оставлен: вход в контексте нити — не его актёр
            return Optional.empty();
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            // след оставлен, а актёра фильтры не установили — например, предъявленный ключ не прошёл проверку
            return Optional.empty();
        }
        String sessionId = AuthenticationTrace.sessionId(request);
        if (authentication.getPrincipal() instanceof User user && user.isEnabled()) {
            return Optional.of(new Identified(user.getUsername(), user.getDisplayName(), sessionId, method, null));
        }
        if (authentication.getPrincipal() instanceof ApiKeyPrincipal apiKey && apiKey.apiKey() != null) {
            var key = apiKey(apiKey);
            return Optional.of(new Identified(key.userId(), null, sessionId,
                    AuthenticationTrace.API_KEY, key.onBehalfOf(), key));
        }
        return Optional.empty();
    }

    /** Only the principal established by the key filter can supply an authenticated actor. */
    public static AuthenticationEvents.ApiKey apiKey(ApiKeyPrincipal principal) {
        var key = principal.apiKey();
        return new AuthenticationEvents.ApiKey(key.getId(), key.getName(), key.getCreatedBy(),
                key.getRevokedAt() != null, principal.keyType() == null ? null : principal.keyType().name(),
                principal.actorUserId(), principal.actorLogin());
    }
}

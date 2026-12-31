package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents.ApiKey;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;

import java.io.IOException;
import java.util.List;

public class ApiKeyAuthFilter extends OncePerRequestFilter {
    private static final String AUTH_SCHEME = "ApiKey ";
    private static final String BEARER_SCHEME = "Bearer ";

    private final ApiKeyQueryUseCase apiKeyQueryUseCase;
    /** Слушатель событий аутентификации; null — в этой роли его нет (журнал действий не собран). */
    private final AuthenticationEvents events;

    public ApiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase, AuthenticationEvents events) {
        this.apiKeyQueryUseCase = apiKeyQueryUseCase;
        this.events = events;
    }

    private static final String EXTERNAL = JsonAuthErrorHandler.EXTERNAL_API_PATH;

    private static boolean permits(HttpServletRequest request, ApiKeyEntity key) {
        if (!request.getRequestURI().startsWith(request.getContextPath() + EXTERNAL)) {
            return false;
        }
        if (key.getKeyType() == ApiKeyActor.Type.USER) {
            return true;
        }
        if (key.getKeyType() != ApiKeyActor.Type.SYSTEM) {
            return false;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return ("POST".equals(request.getMethod()) && path.equals(EXTERNAL + "runs/launch"))
                || ("GET".equals(request.getMethod())
                    && path.matches(EXTERNAL + "runs/[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        ApiKeyAuthentication check = null;
        String rawToken = null;
        String keyInBearerScheme = null;
        if (header != null && header.startsWith(AUTH_SCHEME)) {
            rawToken = header.substring(AUTH_SCHEME.length()).strip();
            check = apiKeyQueryUseCase.checkApiKey(rawToken);
            if (check.authenticated()) {
                ApiKeyEntity key = check.key();
                var auth = new UsernamePasswordAuthenticationToken(
                        new ApiKeyPrincipal(key, check.actorLogin()),
                        null,
                        permits(request, key) ? List.of(new SimpleGrantedAuthority("ROLE_API_KEY")) : List.of()
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
                // у запроса по ключу нет сессии: слушателю идёт идентификатор самого ключа
                if (events != null) {
                    events.recognized(request, AuthenticationEvents.API_KEY, key.getId());
                }
            } else if (events != null) {
                // способ входа, который предъявили, виден и у отказа
                events.recognized(request, AuthenticationEvents.API_KEY, null);
            }
        } else if (header != null && header.startsWith(BEARER_SCHEME)) {
            // ключ в чужой схеме фильтр не проверяет и сессией он не является — но слушателю виден
            String bearer = header.substring(BEARER_SCHEME.length()).strip();
            if (AuthSchemes.isApiKeyInBearerScheme(bearer)) {
                keyInBearerScheme = bearer;
            }
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            // код ответа известен только после обработки запроса — событие пишет настоящий
            int status = response.getStatus();
            if (events == null) {
                return;
            }
            if (check != null && !check.authenticated()) {
                // причина отказа уходит именем своей константы: перечисление знает только identity
                events.apiKeyRejected(request, status, rawToken, eventsKey(check), check.rejection().name());
            } else if (check != null) {
                events.apiKeyAuthenticated(request, status, eventsKey(check));
            }
            if (keyInBearerScheme != null) {
                events.apiKeyInBearerScheme(request, status, keyInBearerScheme);
            }
        }
    }

    /** Факты ключа для слушателя; null — ключ неизвестен. */
    private static ApiKey eventsKey(ApiKeyAuthentication check) {
        var key = check.key();
        if (key == null) return null;
        return new ApiKey(key.getId(), key.getName(), key.getCreatedBy(), key.getRevokedAt() != null,
                key.getKeyType() == null ? null : key.getKeyType().name(), key.getActorUserId(), check.actorLogin());
    }
}

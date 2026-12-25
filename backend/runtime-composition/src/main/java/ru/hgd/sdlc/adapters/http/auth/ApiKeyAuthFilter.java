package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.adapters.http.auth.AuthEventJournal.ApiKey;
import ru.hgd.sdlc.adapters.http.auth.AuthEventJournal.KeyRejection;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;

import java.io.IOException;
import java.util.List;

public class ApiKeyAuthFilter extends OncePerRequestFilter {
    private static final String AUTH_SCHEME = "ApiKey ";
    private static final String BEARER_SCHEME = "Bearer ";

    private final ApiKeyQueryUseCase apiKeyQueryUseCase;
    /** Журнал событий аутентификации; null — журнал в этой роли не ведётся. */
    private final AuthEventJournal journal;

    public ApiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase, AuthEventJournal journal) {
        this.apiKeyQueryUseCase = apiKeyQueryUseCase;
        this.journal = journal;
    }

    /** Журнал фильтра; null — журнал в этой роли не ведётся. */
    AuthEventJournal journal() {
        return journal;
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
                        new ApiKeyPrincipal(key),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
                // у запроса по ключу нет сессии: в журнал идёт идентификатор самого ключа
                AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY, key.getId());
            } else {
                // способ входа, который предъявили, виден и у отказа
                AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY,
                        check.key() == null ? null : check.key().getId());
            }
        } else if (header != null && header.startsWith(BEARER_SCHEME)) {
            // ключ в чужой схеме фильтр не проверяет и сессией он не является — но журналу виден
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
            if (journal == null) {
                return;
            }
            if (check != null && !check.authenticated()) {
                journal.apiKeyRejected(request, status, rawToken, journalKey(check.key()), keyRejection(check));
            } else if (check != null) {
                journal.apiKeyAuthenticated(request, status, journalKey(check.key()));
            }
            if (keyInBearerScheme != null) {
                journal.apiKeyInBearerScheme(request, status, keyInBearerScheme);
            }
        }
    }

    /** Факты ключа для журнала; null — ключ неизвестен. */
    private static ApiKey journalKey(ApiKeyEntity key) {
        return key == null ? null
                : new ApiKey(key.getId(), key.getName(), key.getCreatedBy(), key.getRevokedAt() != null);
    }

    private static KeyRejection keyRejection(ApiKeyAuthentication check) {
        return KeyRejection.valueOf(check.rejection().name());
    }
}

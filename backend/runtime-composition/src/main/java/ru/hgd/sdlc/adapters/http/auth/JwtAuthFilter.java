package ru.hgd.sdlc.adapters.http.auth;

import lombok.RequiredArgsConstructor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.application.auth.exception.AccountDisabledException;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.util.List;

/**
 * Bearer-фильтр JWT-токенов внешнего IdP. Провайдеро-независим: валидация —
 * JwtDecoder (JWKS + iss/aud/срок), identity и роли — OidcUserResolver.
 * Порядок в цепочке: после ApiKeyAuthFilter, до TokenAuthFilter (opaque-сессии):
 * детекция по форме credential — две точки = JWT (сессии — UUID без точек).
 */
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtDecoder jwtDecoder;
    private final OidcUserResolver userResolver;
    private final JsonAuthErrorHandler errorHandler;
    private final ProviderLoginJournal loginJournal;
    /** Журнал отклонённых токенов; null — журнал в этом контексте не ведётся (роль без журнала). */
    private final AuthEventJournal journal;

    public JwtAuthFilter(JwtDecoder jwtDecoder, OidcUserResolver userResolver, JsonAuthErrorHandler errorHandler,
                         ProviderLoginJournal loginJournal) {
        this(jwtDecoder, userResolver, errorHandler, loginJournal, null);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = header.substring(BEARER_PREFIX.length()).strip();
        // Не JWT по форме (без двух точек) — не мешаем: возможно, это opaque-токен
        // сессии, его обрабатывает TokenAuthFilter ниже по цепочке.
        if (!looksLikeJwt(token)) {
            filterChain.doFilter(request, response);
            return;
        }
        // Дальше токен определённо JWT-формы: opaque-фильтру он не принадлежит,
        // поэтому невалидный/неузнанный JWT — сразу 401 (в общем API-конверте),
        // без падения в anonymous и без ненужного lookup'а сессии.
        User user;
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(token);
            user = userResolver.resolve(jwt);
        } catch (JwtException e) {
            // сообщение декодера собрано из знаков неподписанного токена: в журнал приложения и в журнал
            // действий идёт только причина отказа; предъявленный, но отвергнутый токен след оставляет
            JwtRejection rejection = JwtRejections.of(e);
            // в журнал приложения и событий — только код причины: текст декодера собран из знаков предъявленного токена
            log.warn("JWT rejected: {} ({})", rejection.code(), e.getClass().getSimpleName());
            if (journal != null) {
                journal.providerTokenRejected(request, HttpServletResponse.SC_UNAUTHORIZED, token, rejection);
            }
            writeUnauthorized(request, response);
            return;
        } catch (AccountDisabledException e) {
            log.warn("JWT login denied: account disabled");
            writeUnauthorized(request, response);
            return;
        }
        if (user == null) {
            // отклонение записано распознавателем: у токена нет издателя или субъекта, либо личность не привязана
            log.warn("JWT not mapped to a user (no issuer or subject, or no identity link)");
            writeUnauthorized(request, response);
            return;
        }
        List<SimpleGrantedAuthority> authorities = user.getEffectiveRoles().stream()
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                .toList();
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(user, token, authorities);
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AuthenticationTrace.mark(request, AuthenticationTrace.OIDC, null);
        // токен запоминается до обработки запроса: параллельные запросы интерфейса после входа
        // не оставляют вторую строку входа
        boolean firstRequestOfTheToken = loginJournal != null && loginJournal.firstRequest(jwt);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // событие входа — после обработки запроса, с настоящим кодом ответа: первый запрос с токеном
            // мог получить и 403, и 404, а не только 200
            if (firstRequestOfTheToken) {
                loginJournal.loggedIn(user, jwt, userResolver.roleFromToken(jwt), request, response.getStatus());
            }
        }
    }

    private void writeUnauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        errorHandler.commence(request, response, new BadCredentialsException("Invalid token"));
    }

    /** JWT = три dot-separated base64url-сегмента: header.payload.signature. */
    static boolean looksLikeJwt(String token) {
        if (token == null || token.length() < 5) {
            return false;
        }
        return token.chars().filter(c -> c == '.').count() == 2;
    }

    // См. TokenAuthFilter: ERROR-dispatch проходит AuthorizationFilter, заголовок
    // в request сохраняется — повторная аутентификация безопасна и idempotentна.
    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}

package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.util.List;
public class TokenAuthFilter extends OncePerRequestFilter {
    private final AuthQueryUseCase authQueryUseCase;
    public TokenAuthFilter(AuthQueryUseCase authQueryUseCase) {
        this.authQueryUseCase = authQueryUseCase;
    }
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        // JWT-shaped Bearer (2 точки) обрабатывает JwtAuthFilter выше по цепочке:
        // сессии — непрозрачные UUID без точек, здесь такой токен не бывает.
        // Пропускаем целиком, включая clearContext(), — иначе затёрли бы контекст,
        // установленный JWT-фильтром.
        if (isJwtBearer(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        // Запрос уже аутентифицирован более ранним фильтром: при включённом OIDC
        // порядок ApiKey → JWT → opaque делает этот фильтр последним, и
        // clearContext() ниже затирал ApiKey-аутентификацию — external-API
        // получал 401. Контекст в начале запроса пуст (SecurityContextHolderFilter),
        // поэтому не-null здесь — только результат работы ApiKey/JWT-фильтров.
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }
        SecurityContextHolder.clearContext();
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length());
            AuthQueryUseCase.AuthenticatedSession session = authQueryUseCase.authenticateSession(token);
            User user = session == null ? null : session.user();
            // Disabled уже после выдачи сессии: disable убивает сессии сервисом,
            // это — защита на случай гонки/сессий, выданных до изменений
            if (user != null && user.isEnabled()) {
                AuthenticationTrace.mark(request, AuthenticationTrace.SESSION, session.sessionId());
                List<SimpleGrantedAuthority> authorities = user.getEffectiveRoles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(user, null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean isJwtBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        return JwtAuthFilter.looksLikeJwt(header.substring("Bearer ".length()).strip());
    }

    // AuthorizationFilter авторизует и ERROR-dispatch (в т.ч. include /error из Tomcat),
    // а OncePerRequestFilter по умолчанию его пропускает — контекст оказывался пустым,
    // и рендер страницы ошибки отбрасывался как Access Denied даже для валидного токена.
    // Сессии stateless, заголовок в request сохраняется — повторная аутентификация безопасна.
    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}

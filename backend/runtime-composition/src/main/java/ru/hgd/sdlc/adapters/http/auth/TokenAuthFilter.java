package ru.hgd.sdlc.adapters.http.auth;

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
import java.util.UUID;

public class TokenAuthFilter extends OncePerRequestFilter {
    private static final String REJECTION_RECORDED = TokenAuthFilter.class.getName() + ".rejectionRecorded";

    /**
     * Предъявленный токен, который не аутентифицировал запрос: либо строка сессии уже удалена (выход,
     * очистка истёкших), либо сессия ещё есть, а учётная запись отключена.
     */
    private record Rejected(String token, User disabledAccount, UUID sessionId) {
    }

    private final AuthQueryUseCase authQueryUseCase;
    /** Слушатель событий аутентификации; null — в этой роли его нет (журнал действий не собран). */
    private final AuthenticationEvents events;
    /** Включён ли вход по токену внешнего провайдера: тогда JWT-подобный носитель разбирает его фильтр выше по цепочке. */
    private final boolean providerLogin;

    public TokenAuthFilter(AuthQueryUseCase authQueryUseCase) {
        this(authQueryUseCase, null, false);
    }

    public TokenAuthFilter(AuthQueryUseCase authQueryUseCase, AuthenticationEvents events) {
        this(authQueryUseCase, events, false);
    }

    /** Слушатель и признак входа через провайдера вместе — так фильтр собирает конфигурация цепочки. */
    public TokenAuthFilter(AuthQueryUseCase authQueryUseCase, AuthenticationEvents events, boolean providerLogin) {
        this.authQueryUseCase = authQueryUseCase;
        this.events = events;
        this.providerLogin = providerLogin;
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
            if (providerLogin) {
                filterChain.doFilter(request, response);
                return;
            }
            rejectedWithoutProviderLogin(request, response, filterChain);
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
        Rejected rejected = null;
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length());
            AuthQueryUseCase.AuthenticatedSession session = authQueryUseCase.authenticateSession(token);
            User user = session == null ? null : session.user();
            // Disabled уже после выдачи сессии: disable убивает сессии сервисом,
            // это — защита на случай гонки/сессий, выданных до изменений
            if (user != null && user.isEnabled()) {
                if (events != null) {
                    events.recognized(request, AuthenticationEvents.SESSION, session.sessionId());
                }
                List<SimpleGrantedAuthority> authorities = user.getEffectiveRoles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(user, null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } else if (events != null && !AuthSchemes.isApiKeyInBearerScheme(token.strip())) {
                // ключ API в схеме Bearer записывает фильтр ключей — той же строкой, а не «неизвестным токеном»
                rejected = rejection(token, session, user);
            }
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            // ответ 401 пишет точка входа дальше по цепочке: событие ждёт настоящий код ответа
            // при диспетчеризации ошибки фильтр проходит запрос ещё раз: отказ записывается один раз
            if (rejected != null && request.getAttribute(REJECTION_RECORDED) == null) {
                request.setAttribute(REJECTION_RECORDED, Boolean.TRUE);
                int status = response.getStatus();
                if (rejected.disabledAccount() != null) {
                    User disabled = rejected.disabledAccount();
                    events.sessionOfDisabledAccount(request, status, disabled.getUsername(),
                            disabled.getDisplayName(), rejected.sessionId());
                } else {
                    events.sessionTokenRejected(request, status, rejected.token());
                }
            }
        }
    }

    /**
     * Вход по токену внешнего провайдера выключен: проверить JWT-подобный носитель некому — он предъявлен
     * и отвергнут. Запрос идёт цепочкой без входа, ответ клиенту прежний; событие — после обработки запроса.
     */
    private void rejectedWithoutProviderLogin(HttpServletRequest request, HttpServletResponse response,
                                              FilterChain filterChain) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);
        } finally {
            // цепочка не аутентифицировала запрос таким носителем — тогда он и вправду отвергнут;
            // при диспетчеризации ошибки фильтр проходит запрос ещё раз: отказ записывается один раз
            if (events != null && SecurityContextHolder.getContext().getAuthentication() == null
                    && request.getAttribute(REJECTION_RECORDED) == null) {
                request.setAttribute(REJECTION_RECORDED, Boolean.TRUE);
                String bearer = request.getHeader("Authorization").substring("Bearer ".length());
                events.providerTokenRejected(request, response.getStatus(), bearer.strip(), null);
            }
        }
    }

    /** Предъявленный токен не аутентифицировал запрос: неизвестный токен либо сессия отключённой учётной записи. */
    private Rejected rejection(String token, AuthQueryUseCase.AuthenticatedSession session, User user) {
        if (session != null && user != null) {
            return new Rejected(token, user, session.sessionId());
        }
        return new Rejected(token, null, null);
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

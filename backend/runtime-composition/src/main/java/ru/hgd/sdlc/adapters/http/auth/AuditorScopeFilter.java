package ru.hgd.sdlc.adapters.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;

/**
 * Аудитор видит только журнал действий пользователей — и больше ничего в платформе.
 * Гарантируется на уровне API, а не только меню: любой запрос аудитора вне журнала
 * и служебных эндпоинтов входа получает 403.
 */
public class AuditorScopeFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuditorScopeFilter.class);

    private final ObjectMapper objectMapper;
    private final AccessDeniedRecorder accessDeniedRecorder;

    public AuditorScopeFilter(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    public AuditorScopeFilter(ObjectMapper objectMapper, AccessDeniedRecorder accessDeniedRecorder) {
        this.objectMapper = objectMapper;
        this.accessDeniedRecorder = accessDeniedRecorder;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof User user
                && user.hasGlobalRole(GlobalRole.AUDITOR) && !isAllowed(request)) {
            log.debug("auditor_scope_denied method={} uri={}", request.getMethod(), request.getRequestURI());
            // аудитора не пускают в чужой раздел — попытка попадает в журнал действий
            if (accessDeniedRecorder != null) {
                // проверка знает лишь то, что аудитора не пускает его роль: открыто любой другой
                accessDeniedRecorder.recordDenied(request, HttpStatus.FORBIDDEN.value(),
                        "Auditor access is limited to the user activity journal",
                        IdentityAuthorization.ANY_ROLE_BUT_AUDITOR);
            }
            if (!response.isCommitted()) {
                response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER, ServletRequestContextAdapter.requestId(request));
                response.setStatus(HttpStatus.FORBIDDEN.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding("UTF-8");
                objectMapper.writeValue(response.getWriter(), ApiError.of("forbidden",
                        "Auditor access is limited to the user activity journal"));
            }
            return;
        }
        filterChain.doFilter(request, response);
    }

    static boolean isAllowed(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (!path.startsWith("/api/")) {
            return true;
        }
        return path.startsWith("/api/user-activity") || path.startsWith("/api/auth/");
    }
}

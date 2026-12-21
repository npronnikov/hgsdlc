package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.io.IOException;

/**
 * Журнал приложения — только операторам, и отказ неоператору попадает в журнал действий с тем
 * кодом, который получил клиент. Маршрут отдаёт один text/event-stream: с другим Accept запрос
 * до обработчика не доходит и перехватчик его не видит, а с text/event-stream тело отказа
 * клиенту не подходит, и ответ строит контейнер. Поэтому отказ по этому маршруту пишет фильтр:
 * ему известны и актёр, и итоговый ответ. Остальные точки захвата запрос пропускают.
 */
public class AppLogStreamAccessFilter extends OncePerRequestFilter {

    static final String STREAM_PATH = "/api/app-logs/stream";

    private final AuthorizationService authorization;
    // Журнал — необязательная зависимость: в урезанных security-контекстах тестов его бинов нет
    private final AccessDeniedRecorder accessDeniedRecorder;

    public AppLogStreamAccessFilter(AuthorizationService authorization, AccessDeniedRecorder accessDeniedRecorder) {
        this.authorization = authorization;
        this.accessDeniedRecorder = accessDeniedRecorder;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ForbiddenException denied = accessDeniedRecorder == null ? null : denial(request);
        if (denied == null) {
            chain.doFilter(request, response);
            return;
        }
        accessDeniedRecorder.claim(request);
        boolean unhandled = false;
        try {
            chain.doFilter(request, response);
        } catch (Exception ex) {
            // исключение ушло в контейнер: клиент получит страницу ошибки 500
            unhandled = true;
            throw ex;
        } finally {
            record(request, response, unhandled, denied);
        }
    }

    /** Та же проверка, что в контроллере; null — запрос оператора или не к этому маршруту. */
    private ForbiddenException denial(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod()) || !STREAM_PATH.equals(path(request))) {
            return null;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof User user)) {
            return null;
        }
        try {
            authorization.requireLogsView(user);
            return null;
        } catch (ForbiddenException denied) {
            return denied;
        }
    }

    private void record(HttpServletRequest request, HttpServletResponse response, boolean unhandled,
                        ForbiddenException denied) {
        int status = unhandled && !response.isCommitted()
                ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : response.getStatus();
        if (status >= 400) {
            accessDeniedRecorder.recordClaimed(request, STREAM_PATH, status, denied);
        }
    }

    private static String path(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        return contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)
                ? path.substring(contextPath.length()) : path;
    }
}

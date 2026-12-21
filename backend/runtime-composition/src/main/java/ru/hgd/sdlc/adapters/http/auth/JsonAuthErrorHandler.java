package ru.hgd.sdlc.adapters.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import org.springframework.security.web.access.AccessDeniedHandler;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;

import java.io.IOException;

/**
 * Ответы security-слоя в общем API-конверте ({@code {status:'error', error:{code,...}}}) вместо
 * {@code sendError()}. sendError уходит в ERROR-dispatch: Tomcat рендерит /error через include,
 * security-цепочка применяется к нему повторно уже без SecurityContext (токен-фильтр —
 * OncePerRequestFilter, error-dispatch он пропускает), и anyRequest().authenticated()
 * отклоняет /error. Ответ к тому моменту закоммичен, ExceptionTranslationFilter не может
 * отрисовать ошибку — AccessDeniedException вылетает в Tomcat и логируется как
 * «Servlet.service() threw exception» с полным стектрейсом на каждый обрыв стрима/SSE.
 * Прямая запись в ответ ERROR-dispatch не порождает вовсе.
 */
public final class JsonAuthErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {
    private static final Logger log = LoggerFactory.getLogger(JsonAuthErrorHandler.class);

    private final ObjectMapper objectMapper;
    private final AccessDeniedRecorder accessDeniedRecorder;

    public JsonAuthErrorHandler(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    public JsonAuthErrorHandler(ObjectMapper objectMapper, AccessDeniedRecorder accessDeniedRecorder) {
        this.objectMapper = objectMapper;
        this.accessDeniedRecorder = accessDeniedRecorder;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        // Рутинные 401 (протухший токен, запрос до логина) — не событие: одна строка в DEBUG.
        log.debug("auth_unauthorized method={} uri={}", request.getMethod(), request.getRequestURI());
        // ответ 401 не доходит до перехватчика MVC, а событие истёкшей сессии уже несёт идентификатор запроса
        response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER, ServletRequestContextAdapter.requestId(request));
        write(response, HttpStatus.UNAUTHORIZED,
                ApiError.of("unauthorized", "Authentication is required"));
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        // отказ записывается в журнал: идентификатор запроса возвращается, как и у отказов в контроллере
        response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER, ServletRequestContextAdapter.requestId(request));
        // 403 на уровне filter chain (роль не подходит под матчер URL) — редко и почти всегда
        // сигнал о рассинхроне ролей/роутинга: одна строка WARN без стектрейса.
        log.warn("auth_forbidden method={} uri={}", request.getMethod(), request.getRequestURI());
        // роль не подошла под адрес — попытка обращения без прав попадает в журнал действий
        if (accessDeniedRecorder != null) {
            accessDeniedRecorder.recordDenied(request, HttpStatus.FORBIDDEN.value(),
                    denialOf(request.getRequestURI()), requiredRoleOf(request.getRequestURI()));
        }
        write(response, HttpStatus.FORBIDDEN,
                ApiError.of("forbidden", "Access Denied"));
    }

    /** Адреса двух правил цепочки, которые отказывают вошедшему пользователю; остальным достаточно входа. */
    public static final String EXTERNAL_API_PATH = "/api/external/v1/";
    public static final String ANALYTICS_PATH = "/api/analytics/";
    private static final String EXTERNAL_API_DENIAL = "Access denied: an API key is required";
    private static final String ANALYTICS_DENIAL =
            "Access denied: platform operator or team membership is required";

    /** Матчитер не сообщает, какое правило отказало: оно известно только по адресу запроса. */
    static String requiredRoleOf(String path) {
        if (path.startsWith(EXTERNAL_API_PATH)) {
            return "API_KEY";
        }
        if (path.startsWith(ANALYTICS_PATH)) {
            return IdentityAuthorization.ANY_ROLE_BUT_AUDITOR;
        }
        return null;
    }

    private static String denialOf(String path) {
        if (path.startsWith(EXTERNAL_API_PATH)) {
            return EXTERNAL_API_DENIAL;
        }
        if (path.startsWith(ANALYTICS_PATH)) {
            return ANALYTICS_DENIAL;
        }
        return "Access denied";
    }

    private void write(HttpServletResponse response, HttpStatus status, ApiError body) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), body);
    }
}

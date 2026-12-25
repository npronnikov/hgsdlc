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
import org.springframework.security.web.access.AccessDeniedHandler;
import ru.hgd.sdlc.adapters.http.auth.AccessDeniedJournal;
import ru.hgd.sdlc.adapters.http.auth.AuthEventJournal;
import ru.hgd.sdlc.adapters.http.RequestId;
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
 * <p>
 * Журнал действий для обработчика — необязательный порт: в роли без журнала бина нет, ответы те же.
 * <p>
 * Оба ответа оставляют след в журнале действий: 403 — отказ тому, кто вошёл; 401 без предъявленных
 * учётных данных — анонимное событие, слитое с повторами. 401 с отвергнутыми учётными данными записан
 * фильтрами аутентификации — второй строки об одном запросе не будет.
 */
public final class JsonAuthErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {
    private static final Logger log = LoggerFactory.getLogger(JsonAuthErrorHandler.class);

    private final ObjectMapper objectMapper;
    /** Запись отказов в доступе; null — журнал в этой роли не ведётся. */
    private final AccessDeniedJournal accessDeniedJournal;
    /** Журнал запросов без учётных данных; null — журнал в этом контексте не ведётся. */
    private final AuthEventJournal journal;

    public JsonAuthErrorHandler(ObjectMapper objectMapper) {
        this(objectMapper, null, null);
    }

    public JsonAuthErrorHandler(ObjectMapper objectMapper, AccessDeniedJournal accessDeniedJournal,
                                AuthEventJournal journal) {
        this.objectMapper = objectMapper;
        this.accessDeniedJournal = accessDeniedJournal;
        this.journal = journal;
    }

    public JsonAuthErrorHandler(ObjectMapper objectMapper, AccessDeniedJournal accessDeniedJournal) {
        this(objectMapper, accessDeniedJournal, null);
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        // Рутинные 401 (протухший токен, запрос до логина) — одна строка в DEBUG
        log.debug("auth_unauthorized method={} uri={}", request.getMethod(), request.getRequestURI());
        // ответ 401 не доходит до перехватчика MVC, а событие истёкшей сессии уже несёт идентификатор запроса
        response.setHeader(RequestId.HEADER, RequestId.of(request));
        // учётных данных не предъявляли — запрос анонимен: одно слитое событие на адрес и маршрут за окно.
        // Предъявленные и отвергнутые записал фильтр аутентификации; схему, которую приложение не разбирает,
        // предъявить нельзя — такой запрос тоже анонимен
        if (journal != null && !recognizedScheme(request.getHeader("Authorization"))) {
            journal.unauthenticated(request, HttpStatus.UNAUTHORIZED.value());
        }
        write(response, HttpStatus.UNAUTHORIZED,
                ApiError.of("unauthorized", "Authentication is required"));
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        // идентификатор запроса возвращается, как и у отказов в контроллере: по нему событие находят в журнале
        response.setHeader(RequestId.HEADER, RequestId.of(request));
        // 403 на уровне filter chain (роль не подходит под матчер URL) — редко и почти всегда
        // сигнал о рассинхроне ролей/роутинга: одна строка WARN без стектрейса.
        log.warn("auth_forbidden method={} uri={}", request.getMethod(), request.getRequestURI());
        // роль не подошла под адрес — попытка обращения без прав попадает в журнал действий
        if (accessDeniedJournal != null) {
            accessDeniedJournal.recordDenied(request, HttpStatus.FORBIDDEN.value(),
                    denialOf(request.getRequestURI()), requiredRoleOf(request.getRequestURI()));
        }
        write(response, HttpStatus.FORBIDDEN,
                ApiError.of("forbidden", "Access Denied"));
    }

    /** Адреса двух правил цепочки, которые отказывают вошедшему пользователю; остальным достаточно входа. */
    public static final String EXTERNAL_API_PATH = "/api/external/v1/";
    public static final String ANALYTICS_PATH = "/api/analytics/";
    /** Маршруты, закрытые для всех: входа, который открыл бы их, не существует. */
    public static final String H2_CONSOLE_PATH = "/h2-console/";
    public static final String SCHEDULER_PATH = "/internal/scheduler/";
    /** Роль, которой не хватило на маршрут, закрытый для всех: так журнал пишет это прямо, а не пустым ключом. */
    private static final String REQUIRED_ROLE_DENY_ALL = "none (deny-all route)";
    private static final String EXTERNAL_API_DENIAL = "Access denied: an API key is required";
    private static final String ANALYTICS_DENIAL =
            "Access denied: platform operator or team membership is required";

    /**
     * Матчитер не сообщает, какое правило отказало: оно известно только по адресу запроса.
     * Для маршрута, закрытого для всех, роли нет — и журнал пишет это прямо, а не пустым ключом.
     */
    static String requiredRoleOf(String path) {
        if (path.startsWith(EXTERNAL_API_PATH)) {
            return "API_KEY";
        }
        if (path.startsWith(ANALYTICS_PATH)) {
            return IdentityAuthorization.ANY_ROLE_BUT_AUDITOR;
        }
        if (path.startsWith(H2_CONSOLE_PATH) || path.startsWith(SCHEDULER_PATH)) {
            return REQUIRED_ROLE_DENY_ALL;
        }
        return null;
    }

    /** Заголовок в схеме, которую разбирают фильтры аутентификации: её отказ они и записывают. */
    private static boolean recognizedScheme(String credentials) {
        return credentials != null && (credentials.startsWith("Bearer ") || credentials.startsWith("ApiKey "));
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

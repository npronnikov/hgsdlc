package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Отказ в доступе — событие журнала на любом запросе, включая чтение. Одна точка для трёх
 * мест, где появляется 403: в контроллере или сервисе (тогда перехватчик передаёт исключение),
 * в матчитере адресов security-цепочки и в фильтре аудитора (тогда маршрут неизвестен —
 * остаётся путь запроса). Ответ 401 событием не является. Один запрос — одно событие:
 * несколько точек могут увидеть один и тот же отказ.
 */
@Component
public class AccessDeniedRecorder {

    private static final Logger log = LoggerFactory.getLogger(AccessDeniedRecorder.class);
    private static final int MAX_REASON = 500;
    private static final String RECORDED_ATTRIBUTE = AccessDeniedRecorder.class.getName() + ".recorded";

    private final UserActivityRecorder recorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final ServletRequestContextAdapter contextAdapter;

    public AccessDeniedRecorder(UserActivityRecorder recorder,
                                ActivityDetailsSanitizer sanitizer,
                                ServletRequestContextAdapter contextAdapter) {
        this.recorder = recorder;
        this.sanitizer = sanitizer;
        this.contextAdapter = contextAdapter;
    }

    public void recordDenied(HttpServletRequest request, int statusCode, Throwable failure) {
        recordDenied(request, statusCode, failure, failure == null ? null : failure.getMessage());
    }

    public void recordDenied(HttpServletRequest request, int statusCode, String reason) {
        recordDenied(request, statusCode, null, reason);
    }

    private void recordDenied(HttpServletRequest request, int statusCode, Throwable failure, String reason) {
        try {
            // флаг ставится до записи: ошибка журнала не должна давать вторую попытку тому же запросу
            Boolean recorded = (Boolean) request.getAttribute(RECORDED_ATTRIBUTE);
            request.setAttribute(RECORDED_ATTRIBUTE, true);
            if (Boolean.TRUE.equals(recorded)) {
                return;
            }
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            String userId = null;
                String displayName = null;
                String onBehalfOf = null;
                if (authentication != null && authentication.getPrincipal() instanceof User user) {
                    userId = user.getUsername();
                    displayName = user.getDisplayName();
                } else if (authentication != null
                        && authentication.getPrincipal() instanceof ApiKeyAuthFilter.ApiKeyPrincipal apiKey) {
                    userId = apiKey.apiKey().getCreatedBy();
                    onBehalfOf = "api_key:" + apiKey.apiKey().getName();
                }
                if (userId == null) {
                    return;
                }
                String method = request.getMethod();
                Object patternAttribute = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                String pattern = patternAttribute == null ? null : patternAttribute.toString();
                Map<String, String> variables = UserActivityHttpInterceptor.uriVariables(request);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("resource", pattern != null ? pattern : request.getRequestURI());
                String message = sanitizer.sanitizeValue(cut(reason));
                if (message != null) {
                    details.put("reason", message);
                }
                if (failure instanceof ForbiddenException forbidden && forbidden.getRequiredRole() != null) {
                    details.put("required_role", forbidden.getRequiredRole());
                }
                recorder.recordAfterRequest(UserActivityRecord.builder()
                        .type(UserActivityType.ACCESS_DENIED)
                        .action(pattern != null ? UserActivityRoutes.action(method, pattern)
                                : "http." + method.toLowerCase(Locale.ROOT))
                        .userId(userId)
                        .displayName(displayName)
                        .onBehalfOf(onBehalfOf)
                        .entityType(pattern != null ? UserActivityRoutes.entityType(pattern) : null)
                        .entityId(pattern != null ? UserActivityRoutes.entityId(variables) : null)
                        .projectId(pattern != null ? uuid(UserActivityRoutes.projectId(variables)) : null)
                        .result(ActivityResult.DENIED)
                        .errorCode(failure != null ? failure.getClass().getSimpleName() : "access_denied")
                        .errorMessage(message)
                        .details(details)
                        .context(contextAdapter.of(request, statusCode))
                        .build());
        } catch (RuntimeException auditFailure) {
            // отказ в доступе уже отправлен; ошибка журнала не должна трогать ответ
            log.warn("user_activity_access_denied_record_failed uri={}", request.getRequestURI(), auditFailure);
        }
    }

    private static String cut(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.length() <= MAX_REASON ? trimmed : trimmed.substring(0, MAX_REASON);
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException ex) {
            return null;
        }
    }
}

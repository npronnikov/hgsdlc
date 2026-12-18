package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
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
 * остаётся путь запроса). Четвёртое место — запрос, который отклонён межсетевым экраном
 * security-цепочки: он не доходит до аутентификации, и событие анонимно. Ответ 401 событием
 * не является. Один запрос — одно событие: несколько точек могут увидеть один и тот же отказ.
 * <p>
 * Код отказа стабильный и не зависит от класса исключения: {@code access_denied_role} — проверка
 * назвала нехватившую роль, {@code access_denied_foreign_object} — объект есть, но в другой
 * команде, {@code access_denied} — прочие отказы, {@code request_rejected} — запрос отклонён
 * экраном.
 */
@Component
public class AccessDeniedRecorder {

    private static final Logger log = LoggerFactory.getLogger(AccessDeniedRecorder.class);
    static final String CODE_DENIED = "access_denied";
    static final String CODE_ROLE = "access_denied_role";
    static final String CODE_FOREIGN_OBJECT = "access_denied_foreign_object";
    /** Тип сущности отклонённого вызова: гейт, к которому шёл колбэк. */
    static final String EXTERNAL_GATE = "external_gate";
    /** Запрос не дошёл до проверки прав: его отбросил межсетевой экран security-цепочки. */
    static final String CODE_REJECTED = "request_rejected";
    /** Клиенту отвечают «не найдено», чтобы не раскрыть чужой объект; журнал называет отказ отказом. */
    static final String FOREIGN_OBJECT_MESSAGE = "Access to an object of another team is denied";
    private static final int MAX_REASON = 500;
    private static final String RECORDED_ATTRIBUTE = AccessDeniedRecorder.class.getName() + ".recorded";

    private final UserActivityRecorder recorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final ServletRequestContextAdapter contextAdapter;
    /** null — справочник сущностей не собран (роль worker): в событии остаётся только идентификатор. */
    private final ActivityEntityResolver entityResolver;

    public AccessDeniedRecorder(UserActivityRecorder recorder,
                                ActivityDetailsSanitizer sanitizer,
                                ServletRequestContextAdapter contextAdapter,
                                ActivityEntityResolver entityResolver) {
        this.recorder = recorder;
        this.sanitizer = sanitizer;
        this.contextAdapter = contextAdapter;
        this.entityResolver = entityResolver;
    }

    /** Справочник сущностей читает каталог API; для worker он необязателен. */
    @Autowired
    public AccessDeniedRecorder(UserActivityRecorder recorder,
                                ActivityDetailsSanitizer sanitizer,
                                ServletRequestContextAdapter contextAdapter,
                                ObjectProvider<ActivityEntityResolver> entityResolver) {
        this(recorder, sanitizer, contextAdapter, entityResolver.getIfAvailable());
    }

    public void recordDenied(HttpServletRequest request, int statusCode, Throwable failure) {
        recordDenied(request, statusCode, failure, failure == null ? null : failure.getMessage(), null);
    }

    public void recordDenied(HttpServletRequest request, int statusCode, String reason) {
        recordDenied(request, statusCode, null, reason, null);
    }

    /** {@code requiredRole} — роль, которой не хватило, когда проверка знает её, но не бросает исключение. */
    public void recordDenied(HttpServletRequest request, int statusCode, String reason, String requiredRole) {
        recordDenied(request, statusCode, null, reason, requiredRole);
    }

    private void recordDenied(HttpServletRequest request, int statusCode, Throwable failure, String reason,
                              String requiredRole) {
        // флаг ставится до записи: ошибка журнала не должна давать второй попытки тому же запросу
        Boolean recorded = (Boolean) request.getAttribute(RECORDED_ATTRIBUTE);
        request.setAttribute(RECORDED_ATTRIBUTE, true);
        if (Boolean.TRUE.equals(recorded)) {
            return;
        }
        Object patternAttribute = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        denied(request, statusCode, failure, patternAttribute == null ? null : patternAttribute.toString(), reason, requiredRole);
    }

    /**
     * Запрос, который отклонён межсетевым экраном security-цепочки: обходная запись пути,
     * служебные символы в адресе. Экран срабатывает до аутентификации и подбора обработчика,
     * поэтому известны только метод, путь и причина отказа.
     */
    public void recordRejected(HttpServletRequest request, int statusCode, String reason) {
        // флаг ставится до записи: ошибка журнала не должна давать второй попытки тому же запросу
        Boolean recorded = (Boolean) request.getAttribute(RECORDED_ATTRIBUTE);
        request.setAttribute(RECORDED_ATTRIBUTE, true);
        if (Boolean.TRUE.equals(recorded)) {
            return;
        }
        try {
            String message = mask(reason);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("resource", request.getRequestURI());
            if (message != null) {
                details.put("reason", message);
            }
            recorder.recordAfterRequest(UserActivityRecord.builder()
                    .type(UserActivityType.ACCESS_DENIED)
                    .action("http." + request.getMethod().toLowerCase(Locale.ROOT))
                    // актёр задан явно: пустое имя журнал взял бы из контекста нити, а запрос до аутентификации не дошёл
                    .userId(UserActivityRecord.ANONYMOUS)
                    .displayName(UserActivityRecord.ANONYMOUS)
                    .result(ActivityResult.DENIED)
                    .errorCode(CODE_REJECTED)
                    .errorMessage(message)
                    .details(details)
                    .context(contextAdapter.of(request, statusCode))
                    .build());
        } catch (RuntimeException auditFailure) {
            // ответ за экраном уже дан; ошибка журнала не должна его трогать
            log.warn("user_activity_request_rejected_record_failed uri={}", maskedPath(request), auditFailure);
        }
    }

    /**
     * Запрос по открытому маршруту, отклонённый проверкой в службе: входа у актёра нет — авторизация
     * здесь токеном, который проверяет служба, и любой её отказ — попытка снаружи. Ответ клиенту
     * уже дан; известны маршрут, код состояния и текст отказа из него.
     *
     * @param reason текст отказа, который получил клиент; может быть пуст
     */
    public void recordAnonymousDenied(HttpServletRequest request, String pattern, int statusCode, String reason) {
        // флаг ставится до записи: ошибка журнала не должна давать второй попытки тому же запросу
        Boolean recorded = (Boolean) request.getAttribute(RECORDED_ATTRIBUTE);
        request.setAttribute(RECORDED_ATTRIBUTE, true);
        if (Boolean.TRUE.equals(recorded)) {
            return;
        }
        try {
            Map<String, String> variables = UserActivityRoutes.uriVariables(request);
            // объект вызова — внешний гейт: у маршрута с типом провайдера его идентификатор в теле, которое журнал не читает
            String entityId = variables.get("gateId");
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("resource", pattern);
            if (entityId == null && variables.get("providerType") != null) {
                details.put("provider_type", variables.get("providerType"));
            }
            String message = mask(reason);
            if (message != null) {
                details.put("reason", message);
            }
            // неверный токен и запрет адаптером — отказ в доступе; прочие отклонения называет код состояния
            String code = statusCode == 401 || statusCode == 403 ? CODE_DENIED : "http_" + statusCode;
            var record = UserActivityRecord.builder()
                    .type(UserActivityType.ACCESS_DENIED)
                    .action(UserActivityRoutes.action(request.getMethod(), pattern))
                    // актёр задан явно: пустое имя журнал взял бы из контекста нити, а входа в запросе нет
                    .userId(UserActivityRecord.ANONYMOUS)
                    .displayName(UserActivityRecord.ANONYMOUS)
                    .entityType(EXTERNAL_GATE)
                    .entityId(entityId)
                    .projectId(projectOfRun(request, pattern, variables))
                    .result(ActivityResult.DENIED)
                    .errorCode(code)
                    .errorMessage(message)
                    .details(details)
                    .context(contextAdapter.of(request, statusCode));
            recorder.recordAfterRequest(record.build());
        } catch (RuntimeException auditFailure) {
            // ответ уже отправлен; ошибка журнала не должна его трогать
            log.warn("user_activity_anonymous_denied_record_failed uri={}", request.getRequestURI(), auditFailure);
        }
    }

    /** Проект запуска из адреса колбэка: сам запуск к событию не относится, проект — относится. */
    private UUID projectOfRun(HttpServletRequest request, String pattern, Map<String, String> variables) {
        String runId = variables.get("runId");
        UUID projectId = null;
        try {
            if (runId != null && pattern.contains("/{runId}/") && entityResolver != null) {
                projectId = entityResolver.resolve("run", runId, null).map(ActivityEntityResolver.Reference::projectId).orElse(null);
            }
        } catch (RuntimeException lookupFailure) {
            log.debug("user_activity_entity_lookup_failed type=run id={}", runId, lookupFailure);
        }
        return projectId;
    }

    /**
     * Отказ по этому запросу запишет тот, кто знает ответ клиента, — остальные точки захвата
     * его пропускают. Запись — {@link #recordClaimed}.
     */
    public void claim(HttpServletRequest request) {
        request.setAttribute(RECORDED_ATTRIBUTE, true);
    }

    /** Отказ на известном маршруте с тем кодом, который получил клиент: для занявшего запрос через {@link #claim}. */
    public void recordClaimed(HttpServletRequest request, String pattern, int statusCode, Throwable failure) {
        denied(request, statusCode, failure, pattern, failure == null ? null : failure.getMessage(), null);
    }

    private void denied(HttpServletRequest request, int statusCode, Throwable failure, String pattern, String reason,
                        String requiredRole) {
        try {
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
                String code = CODE_DENIED;
                if (failure instanceof ForeignObjectDeniedException) {
                    code = CODE_FOREIGN_OBJECT;
                    reason = FOREIGN_OBJECT_MESSAGE;
                } else if (failure instanceof ForbiddenException forbidden
                        && forbidden.getRequiredRole() != null) {
                    code = CODE_ROLE;
                    requiredRole = forbidden.getRequiredRole();
                }
                String method = request.getMethod();
                Map<String, String> variables = UserActivityRoutes.uriVariables(request);
                String entityType = null;
                String entityId = null;
                String projectId = pattern == null ? null : UserActivityRoutes.projectId(variables);
                if (pattern != null) {
                    entityType = UserActivityRoutes.entityType(pattern);
                    entityId = UserActivityRoutes.entityId(pattern, variables);
                    // список или создание вложенного ресурса проекта не имеют своего идентификатора: отказ — в проекте
                    if (entityId == null && projectId != null) {
                        entityType = "project";
                        entityId = projectId;
                    }
                }
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("resource", pattern != null ? pattern : request.getRequestURI());
                String message = mask(reason);
                if (message != null) {
                    details.put("reason", message);
                }
                if (requiredRole != null) {
                    details.put("required_role", requiredRole);
                }
                recorder.recordAfterRequest(UserActivityRecord.builder()
                        .type(UserActivityType.ACCESS_DENIED)
                        .action(pattern != null ? UserActivityRoutes.action(method, pattern)
                                : "http." + method.toLowerCase(Locale.ROOT))
                        .userId(userId)
                        .displayName(displayName)
                        .onBehalfOf(onBehalfOf)
                        .entityType(entityType)
                        .entityId(entityId)
                        .entityTitle(titleOf(entityType, entityId))
                        .projectId(uuid(projectId))
                        .result(ActivityResult.DENIED)
                        .errorCode(code)
                        .errorMessage(message)
                        .details(details)
                        .context(contextAdapter.of(request, statusCode))
                        .build());
        } catch (RuntimeException auditFailure) {
            // отказ в доступе уже отправлен; ошибка журнала не должна трогать ответ
            log.warn("user_activity_access_denied_record_failed uri={}", maskedPath(request), auditFailure);
        }
    }

    /** Деловое название объекта, к которому отказан доступ; ошибка справочника оставляет только идентификатор. */
    private String titleOf(String entityType, String entityId) {
        try {
            return entityResolver == null ? null
                    : entityResolver.resolve(entityType, entityId).map(ActivityEntityResolver.Reference::title).orElse(null);
        } catch (RuntimeException lookupFailure) {
            // идентификатор пришёл из пути: в нём бывает токен — журнал приложения получает его маскированным
            log.debug("user_activity_entity_lookup_failed type={} id={}", entityType,
                    entityId == null ? null : sanitizer.sanitizeValue(entityId), lookupFailure);
            return null;
        }
    }

    /** Маскировка до усечения: в обрезанном секрете шаблон маскировки его уже не узнает. */
    private String mask(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String masked = sanitizer.sanitizeValue(reason.strip());
        return masked.length() <= MAX_REASON ? masked : masked.substring(0, MAX_REASON);
    }

    /** Путь запроса для журнала приложения — с той же маскировкой, что у события: в пути бывает токен. */
    private String maskedPath(HttpServletRequest request) {
        return sanitizer.sanitizeValue(request.getRequestURI());
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException ex) {
            return null;
        }
    }
}

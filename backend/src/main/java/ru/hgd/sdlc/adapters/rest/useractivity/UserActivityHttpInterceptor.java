package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.DispatcherServlet;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.UserActivityViewCoalescer;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Записывает в журнал действия, пришедшие по HTTP. Работает после ответа, поэтому аудит
 * не влияет на исход запроса.
 * <p>
 * Изменения — по маршруту (имя действия выводится из шаблона пути); для настроек платформы
 * снимок {@code system_settings} берётся до и после, для отслеживаемых сущностей — разница
 * их полей «было — стало». Чтение записывается как просмотр: факт
 * без содержимого, с числом записей и со слиянием повторов. Отказ в доступе — отдельным
 * событием на любом методе. Ошибка — с кодом и полным текстом обработанного исключения.
 */
@Component
public class UserActivityHttpInterceptor implements AsyncHandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(UserActivityHttpInterceptor.class);
    private static final String PRINCIPAL_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".principal";
    /** Потоковый просмотр записан при открытии: завершение потока не пишет его второй раз. */
    private static final String VIEW_RECORDED_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".viewRecorded";
    private static final String SETTINGS_BEFORE_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".settingsBefore";
    private static final String SETTINGS_PREFIX = "/api/settings/";
    private static final int MAX_DIFF_KEYS = 50;
    private static final int MAX_ERROR_MESSAGE = 500;
    private static final int MAX_QUERY_VALUE = 200;
    private static final String MALFORMED_REQUEST_MESSAGE = "Malformed request body or parameter";
    private static final String VALIDATION_FAILED_MESSAGE = "Validation failed";
    private static final List<String> JOURNAL_QUERY_PARAMS = List.of(
            "user", "types", "categories", "project_id", "entity_type", "entity_id", "result", "from", "to", "q", "limit");

    private final UserActivityRecorder recorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final SystemSettingStore settingStore;
    private final AssistantConversationRepository conversationRepository;
    private final AssistantProposalRepository proposalRepository;
    private final ServletRequestContextAdapter contextAdapter;
    private final UserActivityViewCoalescer viewCoalescer;
    private final AccessDeniedRecorder accessDeniedRecorder;
    private final ActivityEntityResolver entityResolver;
    private final ActivityEntityChanges entityChanges;

    public UserActivityHttpInterceptor(UserActivityRecorder recorder,
                                       ActivityDetailsSanitizer sanitizer,
                                       SystemSettingStore settingStore,
                                       AssistantConversationRepository conversationRepository,
                                       AssistantProposalRepository proposalRepository,
                                       ServletRequestContextAdapter contextAdapter,
                                       UserActivityViewCoalescer viewCoalescer,
                                       AccessDeniedRecorder accessDeniedRecorder,
                                       ActivityEntityResolver entityResolver,
                                       ActivityEntityChanges entityChanges) {
        this.recorder = recorder;
        this.sanitizer = sanitizer;
        this.settingStore = settingStore;
        this.conversationRepository = conversationRepository;
        this.proposalRepository = proposalRepository;
        this.contextAdapter = contextAdapter;
        this.viewCoalescer = viewCoalescer;
        this.accessDeniedRecorder = accessDeniedRecorder;
        this.entityResolver = entityResolver;
        this.entityChanges = entityChanges;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod) {
            // в асинхронной диспетчеризации контекст безопасности нити пуст: актёр берётся из атрибута
            // запроса, который поставлен первым проходом (потоковый ответ ассистента)
            if (request.getDispatcherType() != DispatcherType.ASYNC
                    || request.getAttribute(PRINCIPAL_ATTRIBUTE) == null) {
                request.setAttribute(PRINCIPAL_ATTRIBUTE, SecurityContextHolder.getContext().getAuthentication());
            }
            if (UserActivityRoutes.isMutating(request.getMethod())
                    && !UserActivityRoutes.isReadThrough(request.getMethod(), bestPattern(request))) {
                response.setHeader("X-Request-Id", ServletRequestContextAdapter.requestId(request));
                String pattern = bestPattern(request);
                if (UserActivityRoutes.classify(request.getMethod(), pattern) == UserActivityRoutes.Kind.SETTINGS) {
                    request.setAttribute(SETTINGS_BEFORE_ATTRIBUTE, snapshotSettings());
                }
                entityChanges.captureBefore(request, pattern);
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        try {
            record(request, response, handler, ex);
        } catch (RuntimeException auditFailure) {
            log.warn("user_activity_http_record_failed method={} uri={}",
                    request.getMethod(), request.getRequestURI(), auditFailure);
        }
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // потоковый ответ живёт минутами и завершается обрывом связи: просмотр фиксируется в момент открытия
        if (handler instanceof HandlerMethod && !UserActivityRoutes.isMutating(request.getMethod())
                && UserActivityRoutes.isView(request.getMethod(), bestPattern(request))) {
            try {
                request.setAttribute(VIEW_RECORDED_ATTRIBUTE, true);
                recordView(request, bestPattern(request), response.getStatus(), null);
            } catch (RuntimeException auditFailure) {
                log.warn("user_activity_http_record_failed method={} uri={}",
                        request.getMethod(), request.getRequestURI(), auditFailure);
            }
        }
    }

    private void record(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!(handler instanceof HandlerMethod)) {
            return;
        }
        String method = request.getMethod();
        String pattern = bestPattern(request);
        boolean mutating = UserActivityRoutes.isMutating(method);
        boolean readThrough = UserActivityRoutes.isReadThrough(method, pattern);
        UserActivityRoutes.Kind kind = UserActivityRoutes.classify(method, pattern);
        boolean view = readThrough || (!mutating && UserActivityRoutes.isView(method, pattern));
        // успех записывает служба, и перехватчик маршрут пропускает; неудача должна остаться в журнале
        boolean failedAccountOperation = kind == UserActivityRoutes.Kind.SKIP
                && UserActivityRoutes.isAccountManagement(method, pattern);
        int status = response.getStatus();
        if (status == 401) {
            // запрос без действующего входа — не действие человека
            return;
        }
        // исключение, обработанное advice, до afterCompletion не доходит: Spring оставляет его в атрибуте запроса
        Throwable failure = ex != null ? ex : resolvedException(request);
        // чужой объект отвечает 404, чтобы не раскрывать его существование, — отказ виден только здесь
        if (status == 403 || status == 404 && failure instanceof ForeignObjectDeniedException) {
            // отказ доступа — на любом маршруте, в том числе оставленном службе
            accessDeniedRecorder.recordDenied(request, status, failure);
            return;
        }
        if (kind == UserActivityRoutes.Kind.SKIP && !view && !failedAccountOperation) {
            return;
        }
        if (kind == UserActivityRoutes.Kind.JOURNAL_ACCESS) {
            recordJournalAccess(request, status, failure);
            return;
        }
        if (view) {
            // отказ доступа записан выше, 4xx — не просмотр; неудачное чтение видно только по ошибке сервера
            if (status < 400 || status >= 500 && request.getAttribute(VIEW_RECORDED_ATTRIBUTE) == null) {
                recordView(request, pattern, status, failure);
            }
            return;
        }
        if (kind == UserActivityRoutes.Kind.SKIP) {
            if (status < 400 || IdempotencyInterceptor.isReplay(request)) {
                return;
            }
            kind = UserActivityRoutes.Kind.MUTATION;
        }
        // повтор идемпотентного запроса возвращает сохранённый ответ — нового действия не было
        if (IdempotencyInterceptor.isReplay(request)) {
            return;
        }
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        Map<String, String> variables = uriVariables(request);
        UUID pathProjectId = parseUuid(UserActivityRoutes.projectId(variables));
        var record = UserActivityRecord.builder()
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                // проекта нет в пути (удаление расписания), а после ответа сущности уже нет — берём снятый до запроса
                .projectId(pathProjectId != null ? pathProjectId : entityChanges.projectId(request))
                .result(result(ex, status))
                .errorCode(errorCode(failure, status))
                .errorMessage(errorMessage(failure))
                .context(contextAdapter.of(request, status));
        switch (kind) {
            case MUTATION -> {
                boolean publication = UserActivityRoutes.isPublication(pattern);
                String entityType = UserActivityRoutes.entityType(pattern);
                String pathEntityId = publication
                        ? UserActivityRoutes.publicationEntityId(pattern, variables)
                        : UserActivityRoutes.entityId(pattern, variables);
                // у создания идентификатор появляется только в ответе — берём из него
                String createdId = ActivityResponseFacts.createdId(request);
                String entityId = UserActivityRoutes.creates(method, pattern)
                        ? firstNonNull(createdId, pathEntityId)
                        : firstNonNull(pathEntityId, createdId);
                record.type(UserActivityType.USER_MUTATION)
                        .action(UserActivityRoutes.action(method, pattern))
                        .entityType(entityType)
                        .entityId(entityId);
                Map<String, Object> details = new LinkedHashMap<>();
                if (publication) {
                    details.put("version", String.valueOf(variables.get("version")));
                    details.put("kind", entityType);
                    // approve, withdraw и retry уходят без тела — advice не вызывается
                    details.put("decision", UserActivityRoutes.lastSegment(pattern));
                }
                String version = ActivityResponseFacts.version(request);
                if (version != null) {
                    details.put("version", version);
                }
                putChange(details, entityChanges.details(request, method, entityType, entityId,
                        parseUuid(UserActivityRoutes.projectId(variables)), status < 400 && failure == null));
                record.details(merged(request, details));
            }
            case SETTINGS -> {
                // сущность у настройки есть не всегда: у сервера MCP из общих настроек — сам сервер
                String entityType = UserActivityRoutes.entityType(pattern);
                boolean tracked = entityChanges.tracked(entityType);
                String entityId = tracked
                        ? firstNonNull(UserActivityRoutes.entityId(pattern, variables), ActivityResponseFacts.createdId(request))
                        : null;
                Map<String, Object> details = new LinkedHashMap<>();
                if (settingsDiff(request) instanceof Map<?, ?> settingsDiff) {
                    settingsDiff.forEach((key, value) -> details.put(String.valueOf(key), value));
                }
                putChange(details, tracked ? entityChanges.details(request, method, entityType, entityId, null,
                        status < 400 && failure == null) : null);
                record.type(UserActivityType.ADMIN_SETTINGS_CHANGED)
                        .action("settings." + UserActivityRoutes.action(method, pattern.substring(SETTINGS_PREFIX.length())))
                        .details(merged(request, details));
                // сохранение, ничего не менявшее, — не изменение; неуспешный ответ записывается и без разницы
                if (status < 400 && failure == null && !tracked && record.build().getDetails().isEmpty()) {
                    return;
                }
                if (tracked) {
                    record.entityType(entityType).entityId(entityId);
                }
            }
            case ASSISTANT_REQUEST -> {
                UUID conversationId = parseUuid(variables.get("id"));
                record.type(UserActivityType.ASSISTANT_REQUEST)
                        .action("assistant.request")
                        .entityType("assistant_conversation")
                        .entityId(variables.get("id"))
                        .details(merged(request, Map.of("stream", pattern.endsWith("/stream"))));
                if (conversationId != null) {
                    conversationRepository.findById(conversationId).ifPresent(conversation -> {
                        record.entityTitle(conversation.getTitle());
                        // без контекста ключа нет — не храним строку «null»
                        record.details(merged(request, conversation.getContextKey() == null
                                ? Map.of("stream", pattern.endsWith("/stream"))
                                : Map.of("stream", pattern.endsWith("/stream"), "context_key", conversation.getContextKey())));
                    });
                }
            }
            case ASSISTANT_DECIDED -> {
                UUID proposalId = parseUuid(variables.get("id"));
                record.type(UserActivityType.ASSISTANT_DECIDED)
                        .action("assistant.proposal.decided")
                        .entityType("assistant_proposal")
                        .entityId(variables.get("id"));
                if (proposalId != null) {
                    proposalRepository.findById(proposalId).ifPresent(proposal -> {
                        boolean accepted = proposal.getStatus() == ProposalStatus.ACCEPTED;
                        record.entityTitle(accepted ? "accepted" : "declined");
                        Map<String, Object> details = new LinkedHashMap<>();
                        details.put("decision", accepted ? "accepted" : "declined");
                        details.put("conversation_id", String.valueOf(proposal.getConversationId()));
                        record.details(merged(request, details));
                    });
                }
            }
            case JOURNAL_ACCESS, SKIP -> { }
        }
        UserActivityRecord event = record.build();
        if (event.getEntityId() != null) {
            withEntityReference(record, event.getEntityType(), event.getEntityId());
            event = record.build();
        }
        recorder.recordAfterRequest(event);
    }

    /** Название и проект сущности — из справочников; ошибка поиска не мешает событию. */
    private void withEntityReference(UserActivityRecord.UserActivityRecordBuilder record,
                                     String entityType, String entityId) {
        try {
            entityResolver.resolve(entityType, entityId).ifPresent(reference -> {
                if (reference.title() != null) {
                    record.entityTitle(reference.title());
                }
                if (reference.projectId() != null) {
                    record.projectId(reference.projectId());
                }
            });
        } catch (RuntimeException lookupFailure) {
            log.debug("user_activity_entity_lookup_failed type={} id={}", entityType, entityId, lookupFailure);
        }
    }

    /** Отказ в доступе к журналу уходит раньше; сюда попадает успешное чтение и ошибки выборки. */
    private void recordJournalAccess(HttpServletRequest request, int status, Throwable failure) {
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        for (String parameter : JOURNAL_QUERY_PARAMS) {
            String value = request.getParameter(parameter);
            if (value != null && !value.isBlank()) {
                // в поисковой строке может оказаться секрет, который ищут в журнале: хранится только её длина
                if ("q".equals(parameter)) {
                    details.put("q_length", value.length());
                } else {
                    details.put(parameter, value.length() > MAX_QUERY_VALUE ? value.substring(0, MAX_QUERY_VALUE) : value);
                }
            }
        }
        Integer records = ActivityResponseFacts.recordsNumber(request);
        if (records != null) {
            details.put("records_number", records);
        }
        ActivityRequestDetails.merge(request, details);
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_ACCESSED)
                .action("user_activity.list")
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .entityType("user_activity")
                .result(status >= 400 ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(errorCode(failure, status))
                .errorMessage(errorMessage(failure))
                .details(details)
                .context(contextAdapter.of(request, status))
                .build());
    }

    /** Просмотр — факт без содержимого: какой ресурс, вид и число записей; повторы слиты. */
    private void recordView(HttpServletRequest request, String pattern, int status, Throwable failure) {
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        String action = UserActivityRoutes.viewAction(request.getMethod(), pattern);
        String viewKind = UserActivityRoutes.viewKind(pattern);
        boolean adminSection = "admin_section".equals(viewKind);
        String entityType = adminSection ? "admin_section" : UserActivityRoutes.entityType(pattern);
        String entityId = adminSection ? null : UserActivityRoutes.entityId(pattern, uriVariables(request));
        int coalesced = viewCoalescer.offer(
                actor.userId() + "|" + action + "|" + entityType + "|" + entityId);
        if (coalesced == 0) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("view_kind", viewKind);
        if (!"resource".equals(viewKind)) {
            details.put("section", UserActivityRoutes.viewSection(pattern));
        }
        Integer records = ActivityResponseFacts.recordsNumber(request);
        if (records != null) {
            details.put("records_number", records);
        }
        var view = UserActivityRecord.builder()
                .type(UserActivityType.USER_VIEW)
                .action(action)
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .entityType(entityType)
                .entityId(entityId)
                .projectId(parseUuid(UserActivityRoutes.projectId(uriVariables(request))))
                .result(status >= 500 ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(errorCode(failure, status))
                .errorMessage(errorMessage(failure))
                .coalesceCount(coalesced)
                .details(details)
                .context(contextAdapter.of(request, status));
        if (entityId != null) {
            withEntityReference(view, entityType, entityId);
        }
        recorder.recordAfterRequest(view.build());
    }

    private Actor actor(Object principal) {
        if (principal instanceof Authentication authentication && authentication.getPrincipal() instanceof User user) {
            return new Actor(user.getUsername(), user.getDisplayName(), null);
        }
        if (principal instanceof Authentication authentication
                && authentication.getPrincipal() instanceof ApiKeyAuthFilter.ApiKeyPrincipal apiKey) {
            return new Actor(apiKey.apiKey().getCreatedBy(), null, "api_key:" + apiKey.apiKey().getName());
        }
        return null;
    }

    /** Контроллер мог оставить подробности действия (вердикт, комментарий) — соединяем с остальными. */
    private static Map<String, Object> merged(HttpServletRequest request, Map<String, Object> details) {
        Map<String, Object> merged = new LinkedHashMap<>(details);
        merged.putAll(ActivityRequestDetails.snapshot(request));
        return merged;
    }

    private static void putChange(Map<String, Object> details, Map<String, Object> change) {
        if (change != null) {
            details.putAll(change);
        }
    }

    private static String firstNonNull(String preferred, String fallback) {
        return preferred != null ? preferred : fallback;
    }

    private Map<String, String> snapshotSettings() {
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, SystemSetting> entry : settingStore.loadAll().entrySet()) {
            snapshot.put(entry.getKey(), entry.getValue().getSettingValue());
        }
        return snapshot;
    }

    /** Изменившиеся ключи system_settings; секретные ключи дают только факт изменения. */
    private Map<String, Object> settingsDiff(HttpServletRequest request) {
        if (!(request.getAttribute(SETTINGS_BEFORE_ATTRIBUTE) instanceof Map<?, ?> before)) {
            return null;
        }
        Map<String, String> after = snapshotSettings();
        Map<String, Object> changed = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : after.entrySet()) {
            String key = entry.getKey();
            String oldValue = before.get(key) == null ? null : String.valueOf(before.get(key));
            if (oldValue == null ? entry.getValue() == null : oldValue.equals(entry.getValue())) {
                continue;
            }
            if (changed.size() >= MAX_DIFF_KEYS) {
                changed.put("_truncated", true);
                break;
            }
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("old", sanitizer.sanitizeValue(oldValue));
            change.put("new", sanitizer.sanitizeValue(entry.getValue()));
            changed.put(key, sanitizer.isSecretKey(key) ? Map.of("changed", true) : change);
        }
        return changed;
    }

    private static ActivityResult result(Exception ex, int status) {
        if (ex instanceof ForbiddenException || status == 403) {
            return ActivityResult.DENIED;
        }
        return status >= 400 ? ActivityResult.FAILURE : ActivityResult.SUCCESS;
    }

    /** Код ошибки — класс исключения, если он известен; иначе код состояния ответа. */
    private static String errorCode(Throwable failure, int status) {
        if (failure != null) {
            return failure.getClass().getSimpleName();
        }
        return status >= 400 ? "http_" + status : null;
    }

    /** Полный текст ошибки после маскировки — только для неуспешного ответа. */
    private String errorMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {
            return null;
        }
        // маскировка до усечения: в обрезанном секрете шаблон маскировки его уже не узнает
        String masked = sanitizer.sanitizeValue(clientMessage(failure).strip());
        return masked.length() > MAX_ERROR_MESSAGE ? masked.substring(0, MAX_ERROR_MESSAGE) : masked;
    }

    /**
     * Исключение, которое advice уже превратил в ответ: DispatcherServlet оставляет его
     * в атрибуте запроса, когда ответ записан как тело (а не как страница ошибки).
     */
    /** Текст ошибки для журнала — тот же, что видит клиент, без отклонённых значений из тела запроса. */
    private static String clientMessage(Throwable failure) {
        if (failure instanceof HttpMessageNotReadableException || failure instanceof MethodArgumentTypeMismatchException) {
            return MALFORMED_REQUEST_MESSAGE;
        }
        if (failure instanceof MethodArgumentNotValidException invalid) {
            String fields = invalid.getBindingResult().getFieldErrors().stream()
                    .map(FieldError::getField).distinct().collect(Collectors.joining(", "));
            return fields.isEmpty() ? VALIDATION_FAILED_MESSAGE : VALIDATION_FAILED_MESSAGE + ": " + fields;
        }
        if (failure instanceof BindException) {
            return VALIDATION_FAILED_MESSAGE;
        }
        return failure.getMessage();
    }

    private static Throwable resolvedException(HttpServletRequest request) {
        return request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE) instanceof Throwable failure ? failure : null;
    }

    private static String bestPattern(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? null : pattern.toString();
    }

    static Map<String, String> uriVariables(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables) {
            Map<String, String> result = new LinkedHashMap<>();
            variables.forEach((key, value) -> {
                if (key != null) {
                    result.put(String.valueOf(key), value == null ? null : String.valueOf(value));
                }
            });
            return result;
        }
        return Map.of();
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private record Actor(String userId, String displayName, String onBehalfOf) {
    }
}

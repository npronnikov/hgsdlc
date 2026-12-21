package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityResolver;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityErrorCodes;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.DispatcherServlet;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Записывает в журнал действия, пришедшие по HTTP. Работает после ответа, поэтому аудит
 * не влияет на исход запроса.
 * <p>
 * Изменения — по маршруту (имя действия выводится из шаблона пути); для настроек платформы
 * снимок {@code system_settings} берётся до и после, для отслеживаемых сущностей — разница
 * их полей «было — стало». Успешный запрос, не изменивший состояние, событием не становится.
 * Чтение записывается как просмотр: факт без содержимого, с числом записей и со слиянием
 * повторов. Отказ в доступе — отдельным событием на любом методе. Ошибка — с кодом и полным
 * текстом обработанного исключения. Каждый запрос к API получает заголовок {@code X-Request-Id} —
 * тот же идентификатор стоит в событиях этого запроса.
 */
@Component
public class UserActivityHttpInterceptor implements AsyncHandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(UserActivityHttpInterceptor.class);
    private static final String PRINCIPAL_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".principal";
    /** Потоковый просмотр записан при открытии: завершение потока не пишет его второй раз. */
    private static final String VIEW_RECORDED_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".viewRecorded";
    private static final String SETTINGS_BEFORE_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".settingsBefore";
    private static final String SETTINGS_PREFIX = "/api/settings/";
    /** Объект событий журнала о самом себе: журнал один, его имя и есть идентификатор. */
    static final String JOURNAL_ID = "user_activity";
    static final String JOURNAL_TITLE = "Activity journal";
    static final String CONVERSATION_TITLE = "conversation";
    /** Объект события ремонта каталога: каталог один, его имя и есть идентификатор. */
    static final String CATALOGUE_ID = "catalog";
    private static final String API_PREFIX = "/api/";
    private static final int MAX_DIFF_KEYS = 50;
    private static final int MAX_ERROR_MESSAGE = 500;
    private static final int MAX_QUERY_VALUE = 200;
    /** Сколько параметров выборки называет событие просмотра списка. */
    private static final int MAX_QUERY_PARAMS = 20;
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
            if (isApi(bestPattern(request))) {
                response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER, ServletRequestContextAdapter.requestId(request));
            }
            if (UserActivityRoutes.isMutating(request.getMethod())
                    && !UserActivityRoutes.isReadThrough(request.getMethod(), bestPattern(request))) {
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
                    request.getMethod(), sanitizer.sanitizeValue(request.getRequestURI()), auditFailure);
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
                // путь маскируется как в событии: в пути бывает токен, и журнал приложения не должен получить его
                log.warn("user_activity_http_record_failed method={} uri={}",
                        request.getMethod(), sanitizer.sanitizeValue(request.getRequestURI()), auditFailure);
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
        boolean accountManagement = UserActivityRoutes.isAccountManagement(method, pattern);
        boolean failedServiceCapturedOperation = kind == UserActivityRoutes.Kind.SKIP
                && (accountManagement
                || UserActivityRoutes.isExternalGateAdapter(method, pattern)
                || UserActivityRoutes.isServiceCapturedMutation(method, pattern));
        int status = response.getStatus();
        if (UserActivityRoutes.isExternalGateCallback(method, pattern) && status >= 400) {
            // маршрут открыт без входа: запрос отклонён проверкой токена или состояния, актёра нет
            accessDeniedRecorder.recordAnonymousDenied(request, pattern, status,
                    ActivityResponseFacts.errorMessage(request));
            return;
        }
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
        if (kind == UserActivityRoutes.Kind.SKIP && !view && !failedServiceCapturedOperation) {
            return;
        }
        if (kind == UserActivityRoutes.Kind.JOURNAL_ACCESS) {
            recordJournalAccess(request, status, failure);
            return;
        }
        if (view) {
            // отказ доступа записан выше, 4xx — не просмотр; неудачное чтение видно только по ошибке сервера
            // поток записан при открытии: завершение потока не пишет его второй раз, даже за окном слияния
            if (request.getAttribute(VIEW_RECORDED_ATTRIBUTE) != null) {
                return;
            }
            if (status < 400 || status >= 500) {
                recordView(request, pattern, status, failure);
            }
            return;
        }
        if (kind == UserActivityRoutes.Kind.SKIP) {
            // неудачу, которую служба записала сама, перехватчик не повторяет
            if (status < 400 || IdempotencyInterceptor.isReplay(request)
                    || ServletRequestContextAdapter.failureRecorded(request)) {
                return;
            }
            kind = UserActivityRoutes.Kind.MUTATION;
        }
        // повтор идемпотентного запроса возвращает сохранённый ответ — нового действия не было
        if (IdempotencyInterceptor.isReplay(request)) {
            return;
        }
        // проверка связи с адаптером отвечает 200 и при отказе: успех записывает служба, ей известен исход
        if (status < 400 && UserActivityRoutes.outcomeInResponseBody(pattern)) {
            return;
        }
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        Map<String, String> variables = UserActivityRoutes.uriVariables(request);
        UUID pathProjectId = parseUuid(UserActivityRoutes.projectId(variables));
        var record = UserActivityRecord.builder()
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                // проекта нет в пути (удаление расписания), а после ответа сущности уже нет — берём снятый до запроса
                .projectId(pathProjectId != null ? pathProjectId : entityChanges.projectId(request))
                .result(result(ex, status))
                .errorCode(ActivityErrorCodes.of(failure, status))
                .errorMessage(errorMessage(failure))
                .context(contextAdapter.of(request, status));
        boolean succeeded = status < 400 && failure == null;
        // успех без эффекта не успех: служба, которой известен исход, оставила в запросе код и текст
        ServletRequestContextAdapter.NoEffect noEffect = succeeded
                ? ServletRequestContextAdapter.noEffect(request) : null;
        UUID pathProject = parseUuid(UserActivityRoutes.projectId(variables));
        switch (kind) {
            case MUTATION -> {
                boolean publication = UserActivityRoutes.isPublication(pattern);
                boolean catalogueRepair = UserActivityRoutes.isCatalogueRepair(method, pattern);
                // ремонт каталога меняет записи каталога, а не настройку: его объект — сам каталог
                String entityType = catalogueRepair ? "catalog" : UserActivityRoutes.entityType(pattern);
                String pathEntityId = publication
                        ? UserActivityRoutes.publicationEntityId(pattern, variables)
                        : UserActivityRoutes.entityId(pattern, variables);
                // у создания идентификатор появляется только в ответе — берём из него
                String createdId = ActivityResponseFacts.createdId(request);
                String entityId = UserActivityRoutes.creates(method, pattern)
                        ? firstNonNull(createdId, pathEntityId)
                        : firstNonNull(pathEntityId, createdId);
                if (UserActivityRoutes.creates(method, pattern) && createdId == null && status >= 400) {
                    // сущности не появилось: идентификатор в пути принадлежит тому, из чего её создавали
                    entityType = firstNonNull(UserActivityRoutes.createdFrom(pattern), entityType);
                }
                boolean draftDeletion = UserActivityRoutes.isCatalogueDraftDeletion(method, pattern);
                Map<String, Object> change = draftDeletion
                        ? entityChanges.removedCatalogueDraft(request)
                        : entityChanges.details(request, method, entityType, entityId, pathProject, succeeded);
                // успешный запрос, не изменивший сущность, — не изменение; неуспешный записывается и без разницы
                if (change == null && succeeded && noEffect == null && entityChanges.changedNothing(request)) {
                    return;
                }
                // неудачная операция с учётной записью — то же событие, что успешная: отбор по типу не прячет отказы
                record.type(accountManagement ? UserActivityType.ADMIN_USER_CHANGED : UserActivityType.USER_MUTATION)
                        .action(UserActivityRoutes.namedAction(method, pattern,
                                UserActivityRoutes.action(method, pattern), change, entityChanges.existedBefore(request)))
                        .entityType(entityType)
                        .entityId(catalogueRepair ? CATALOGUE_ID : entityId);
                Map<String, Object> details = new LinkedHashMap<>();
                boolean legacyDecision = UserActivityRoutes.LEGACY_CATALOGUE_DECISIONS.contains(
                        UserActivityRoutes.shape(pattern));
                if (publication || draftDeletion || legacyDecision) {
                    details.put("version", String.valueOf(variables.get("version")));
                    details.put("kind", entityType);
                }
                if (publication || legacyDecision) {
                    // решение уходит без тела — advice не вызывается, имя решения даёт маршрут
                    details.put("decision", publication ? UserActivityRoutes.lastSegment(pattern)
                            : UserActivityRoutes.lastSegment(pattern).toUpperCase(Locale.ROOT));
                }
                String version = ActivityResponseFacts.version(request);
                if (version != null) {
                    details.put("version", version);
                }
                putChange(details, change);
                if (noEffect != null) {
                    details.put("effect", "none");
                }
                if (catalogueRepair) {
                    catalogueRepairOutcome(request, record, details);
                }
                record.details(merged(request, details));
                withEntityReference(request, record, entityType, entityId, pathProject, change);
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
                Map<String, Object> change = tracked
                        ? entityChanges.details(request, method, entityType, entityId, null, succeeded) : null;
                putChange(details, change);
                // сохранение, ничего не менявшее, — не изменение; неуспешный ответ записывается и без разницы
                if (succeeded && details.isEmpty() && (!tracked || entityChanges.changedNothing(request))) {
                    return;
                }
                String action = "settings." + UserActivityRoutes.action(method, pattern.substring(SETTINGS_PREFIX.length()));
                if (tracked) {
                    record.entityType(entityType).entityId(entityId);
                    action = UserActivityRoutes.namedAction(method, pattern, action, change, false);
                    withEntityReference(request, record, entityType, entityId, null, change);
                } else {
                    // объект изменения настроек — раздел, к которому относится маршрут
                    String section = UserActivityRoutes.settingsSection(pattern);
                    record.entityType("system_settings").entityId(section).entityTitle(section);
                }
                record.type(UserActivityType.ADMIN_SETTINGS_CHANGED).action(action).details(merged(request, details));
            }
            case WORKER_OPERATION -> {
                // команда узлу — действие без «ничего не изменилось»: неудача тоже остаётся строкой
                String workerId = ActivityRequestDetails.snapshot(request).get("worker_id") instanceof String id ? id : null;
                record.type(UserActivityType.ADMIN_SETTINGS_CHANGED)
                        .action(UserActivityRoutes.action(method, pattern))
                        .entityType(UserActivityRoutes.WORKER)
                        .entityId(workerId)
                        .entityTitle(workerId)
                        .details(merged(request, new LinkedHashMap<>()));
            }
            case ASSISTANT_REQUEST -> {
                UUID conversationId = parseUuid(variables.get("id"));
                // заголовок беседы и ключ контекста вводит пользователь: объект назван родовым словом,
                // контекст — размером; событие ищется по идентификатору беседы
                record.type(UserActivityType.ASSISTANT_REQUEST)
                        .action("assistant.request")
                        .entityType("assistant_conversation")
                        .entityId(variables.get("id"))
                        .entityTitle(CONVERSATION_TITLE);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("stream", pattern.endsWith("/stream"));
                if (conversationId != null) {
                    conversationRepository.findById(conversationId).ifPresent(conversation -> {
                        if (conversation.getContextKey() != null) {
                            details.put("context_key_chars", conversation.getContextKey().length());
                        }
                    });
                }
                record.details(merged(request, details));
                // ответ 200, а исход хода называет терминальная строка потока: её код и текст оставлены в запросе
                if (ActivityStreamOutcome.failure(request) instanceof ActivityStreamOutcome.Error error) {
                    record.result(ActivityResult.FAILURE).errorCode(error.code()).errorMessage(masked(error.message()));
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
        if (noEffect != null) {
            // ответ клиенту прежний; в журнале запрос без эффекта — неудача
            record.result(ActivityResult.FAILURE)
                    .errorCode(noEffect.errorCode())
                    .errorMessage(masked(noEffect.errorMessage()));
        }
        // потоковый вызов отвечает 200, а исход называет терминальная строка потока (вопрос ассистенту по гейту)
        UserActivityRecord journalRecord = record.build();
        if ((journalRecord.getResult() == null || journalRecord.getResult() == ActivityResult.SUCCESS)
                && ActivityStreamOutcome.failure(request) instanceof ActivityStreamOutcome.Error streamError) {
            record.result(ActivityResult.FAILURE).errorCode(streamError.code()).errorMessage(masked(streamError.message()));
        }
        recorder.recordAfterRequest(record.build());
    }

    /** Ремонт каталога отвечает 200 и тогда, когда ничего не починил: исход и числа называет тело ответа. */
    private void catalogueRepairOutcome(HttpServletRequest request, UserActivityRecord.UserActivityRecordBuilder record,
                                         Map<String, Object> details) {
        ActivityResponseFacts.CatalogueRepair repair = ActivityResponseFacts.catalogueRepair(request);
        if (repair == null) {
            return;
        }
        details.putAll(repair.facts());
        if ("failed".equals(repair.status())) {
            record.result(ActivityResult.FAILURE).errorCode("catalog_repair_failed").errorMessage(masked(repair.message()));
        } else if ("running".equals(repair.status())) {
            // зеркало каталога занято другим ремонтом: запрос ничего не сделал
            record.result(ActivityResult.FAILURE).errorCode("catalog_repair_running").errorMessage(masked(repair.message()));
        }
    }

    /**
     * Название и проект сущности — из справочников, а для созданной, переименованной или удалённой
     * сущности — из состояния, снятого для события: после удаления справочник её уже не найдёт.
     * Ошибка поиска не мешает событию.
     */
    private void withEntityReference(HttpServletRequest request, UserActivityRecord.UserActivityRecordBuilder record,
                                     String entityType, String entityId, UUID projectId, Map<String, Object> change) {
        try {
            entityResolver.resolve(entityType, entityId, projectId).ifPresent(reference -> {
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
        if (record.build().getEntityTitle() == null) {
            String title = titleOf(entityType, change);
            record.entityTitle(title != null ? title : entityChanges.titleBefore(request, entityType));
        }
    }

    /** Название из деталей изменения: состояние после создания, до удаления либо новое значение переименования. */
    private static String titleOf(String entityType, Map<String, Object> change) {
        if (change == null) {
            return null;
        }
        String title = ActivityEntityProjection.titleOf(entityType, state(change.get("created")));
        if (title != null) {
            return title;
        }
        String nameField = ActivityEntityProjection.titleField(entityType);
        if (nameField != null && change.get("changes") instanceof Map<?, ?> changes
                && changes.get(nameField) instanceof Map<?, ?> renamed
                && renamed.get("new") instanceof String renamedTo && !renamedTo.isBlank()) {
            return renamedTo;
        }
        return ActivityEntityProjection.titleOf(entityType, state(change.get("before")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> state(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : null;
    }

    /** Отказ в доступе к журналу уходит раньше; сюда попадает успешное чтение и ошибки выборки. */
    /**
     * Состав выборки для слияния повторных просмотров: тот же список с другим фильтром — другой просмотр.
     * Постраничные параметры не входят: дозагрузка того же списка узнаётся по числу показанных записей.
     */
    private static String selectionOf(HttpServletRequest request) {
        List<String> selection = new java.util.ArrayList<>();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            if (!"limit".equals(parameter.getKey()) && !"cursor".equals(parameter.getKey())
                    && parameter.getValue() != null && parameter.getValue().length > 0) {
                selection.add(parameter.getKey() + "=" + parameter.getValue()[0]);
            }
        }
        java.util.Collections.sort(selection);
        return String.join("&", selection);
    }

    /** Параметры выборки списка из строки запроса: без пустых, значения маскируются и усекаются. */
    private Map<String, Object> queryOf(HttpServletRequest request) {
        Map<String, Object> query = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            String value = parameter.getValue() == null || parameter.getValue().length == 0 ? null : parameter.getValue()[0];
            if (value == null || value.isBlank() || query.size() >= MAX_QUERY_PARAMS) {
                continue;
            }
            String masked = sanitizer.sanitizeValue(value.strip());
            query.put(parameter.getKey(), masked.length() > MAX_QUERY_VALUE ? masked.substring(0, MAX_QUERY_VALUE) : masked);
        }
        return query;
    }

    /**
     * Какие записи список показал: идентификаторы последних {@value ActivityResponseFacts#MAX_SHOWN_IDS} —
     * хвост списка говорит, что открыто последним; содержимое записей в журнал не попадает.
     * Списки внутри объекта ответа (воркеры, роли, задачи) названы по имени списка.
     */
    private static void nameShown(Map<String, Object> details, Integer records, List<String> shown,
                                  Map<String, List<String>> namedLists) {
        if (!shown.isEmpty()) {
            details.put("shown_ids", shown);
            if (records != null && records > shown.size()) {
                details.put("shown_ids_truncated", true);
            }
        }
        if (!namedLists.isEmpty()) {
            details.put("shown_lists", namedLists);
        }
    }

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
                    // маскировка до усечения: в значении фильтра тоже бывает секрет, пересекающий границу
                    String maskedValue = sanitizer.sanitizeValue(value);
                    details.put(parameter, maskedValue.length() > MAX_QUERY_VALUE
                            ? maskedValue.substring(0, MAX_QUERY_VALUE) : maskedValue);
                }
            }
        }
        Integer records = ActivityResponseFacts.recordsNumber(request);
        if (records != null) {
            details.put("records_number", records);
        }
        // страница по курсору («Показать ещё»): сам курсор непрозрачен, хранится факт страницы
        if (request.getParameter("cursor") != null && !request.getParameter("cursor").isBlank()) {
            details.put("next_page", true);
        }
        nameShown(details, ActivityResponseFacts.recordsNumber(request), ActivityResponseFacts.shownIds(request),
                ActivityResponseFacts.shownLists(request));
        ActivityRequestDetails.merge(request, details);
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(UserActivityType.JOURNAL_ACCESSED)
                .action("user_activity.list")
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .entityType(JOURNAL_ID)
                .entityId(JOURNAL_ID)
                .entityTitle(JOURNAL_TITLE)
                .result(status >= 400 ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(ActivityErrorCodes.of(failure, status))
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
        String section = UserActivityRoutes.viewSection(pattern);
        String entityId = adminSection ? null : UserActivityRoutes.entityId(pattern, UserActivityRoutes.uriVariables(request));
        // список и раздел администрирования — не одна запись, а раздел маршрута: он и называет объект просмотра
        String objectId = entityId != null ? entityId : section;
        Integer records = ActivityResponseFacts.recordsNumber(request);
        List<String> shown = ActivityResponseFacts.shownIds(request);
        // список записей: показано больше, чем в записанном событии окна, — пользователь дозагрузил, пишем отдельно;
        // опрашиваемые журналы запуска и детальные запросы сливаются, как прежде
        Integer shownNumber = !shown.isEmpty() && !"log".equals(viewKind) ? records : null;
        // у опрашиваемых журналов и детальных запросей состав выборки в ключ не входит: их постраничные
        // параметры меняются при каждом опросе
        String selection = shownNumber == null ? "" : selectionOf(request);
        // страница по курсору («Показать ещё» у постраничного списка) — другое показанное, всегда отдельное событие
        boolean furtherPage = shownNumber != null && request.getParameter("cursor") != null
                && !request.getParameter("cursor").isBlank();
        int coalesced = furtherPage ? 1 : viewCoalescer.offer(
                actor.userId() + "|" + action + "|" + entityType + "|" + objectId + "|" + selection, shownNumber);
        if (coalesced == 0) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("view_kind", viewKind);
        if (!"resource".equals(viewKind)) {
            details.put("section", section);
        }
        if (records != null) {
            details.put("records_number", records);
            // чем задан показанный список: параметры выборки запроса (маскируются, как у обращения к журналу)
            Map<String, Object> query = queryOf(request);
            if (!query.isEmpty()) {
                details.put("query", query);
            }
        }
        nameShown(details, records, shown, ActivityResponseFacts.shownLists(request));
        var view = UserActivityRecord.builder()
                .type(UserActivityType.USER_VIEW)
                .action(action)
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .entityType(entityType)
                .entityId(objectId)
                .entityTitle(entityId == null ? section : null)
                .projectId(parseUuid(UserActivityRoutes.projectId(UserActivityRoutes.uriVariables(request))))
                .result(status >= 500 ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(ActivityErrorCodes.of(failure, status))
                .errorMessage(errorMessage(failure))
                .coalesceCount(coalesced)
                .details(details)
                .context(contextAdapter.of(request, status));
        if (entityId != null) {
            UUID projectId = parseUuid(UserActivityRoutes.projectId(UserActivityRoutes.uriVariables(request)));
            withEntityReference(request, view, entityType, entityId, projectId, null);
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

    /** Хранимые строки, а для настроек со значением по умолчанию — действующее значение: его и меняет сохранение. */
    private Map<String, String> snapshotSettings() {
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, SystemSetting> entry : settingStore.loadAll().entrySet()) {
            snapshot.put(entry.getKey(), entry.getValue().getSettingValue());
        }
        snapshot.putAll(settingStore.effectiveSettings());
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
            changed.put(key, sanitizer.isSecretValue(key, oldValue, entry.getValue()) ? Map.of("changed", true) : change);
        }
        return changed;
    }

    private static ActivityResult result(Exception ex, int status) {
        if (ex instanceof ForbiddenException || status == 403) {
            return ActivityResult.DENIED;
        }
        return status >= 400 ? ActivityResult.FAILURE : ActivityResult.SUCCESS;
    }

    /** Полный текст ошибки после маскировки — только для неуспешного ответа. */
    private String errorMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {
            return null;
        }
        return masked(clientMessage(failure).strip());
    }

    private String masked(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        // маскировка до усечения: в обрезанном секрете шаблон маскировки его уже не узнает
        String masked = sanitizer.sanitizeValue(message);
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
        // в тексте Spring повторяются Content-Type и Accept запроса — журналу достаточно факта отказа
        if (failure instanceof HttpMediaTypeNotSupportedException) {
            return "Unsupported media type";
        }
        if (failure instanceof HttpMediaTypeNotAcceptableException) {
            return "Not acceptable";
        }
        if (failure instanceof MissingServletRequestParameterException missing) {
            return "Missing required parameter: " + missing.getParameterName();
        }
        if (failure instanceof MissingServletRequestPartException missing) {
            return "Missing required part: " + missing.getRequestPartName();
        }
        // Spring приводит в сообщении доступа к данным весь оператор: журналу нужна причина от базы
        if (failure instanceof DataAccessException dataAccess) {
            Throwable reason = dataAccess.getMostSpecificCause();
            if (reason != failure && reason.getMessage() != null && !reason.getMessage().isBlank()) {
                return reason.getMessage();
            }
        }
        return failure.getMessage();
    }

    private static Throwable resolvedException(HttpServletRequest request) {
        return request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE) instanceof Throwable failure ? failure : null;
    }

    private static boolean isApi(String pattern) {
        return pattern != null && pattern.startsWith(API_PREFIX);
    }

    private static String bestPattern(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? null : pattern.toString();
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

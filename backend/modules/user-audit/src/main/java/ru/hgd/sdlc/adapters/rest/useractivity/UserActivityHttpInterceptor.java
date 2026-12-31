package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.DispatcherServlet;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace;
import ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier;
import ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityErrorCodes;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.AuthActivity;
import ru.hgd.sdlc.application.useractivity.service.AuditMetrics;
import ru.hgd.sdlc.application.useractivity.service.LogFailures;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Записывает в журнал действия, пришедшие по HTTP. Работает после ответа, поэтому аудит
 * не влияет на исход запроса.
 * <p>
 * Журнал привязан к контроллерам правилом {@link #journals(Class)} по обработчику запроса: действие
 * контроллера (изменение, просмотр, доступ к журналу) записывается по итогу запроса, если запрос дошёл
 * до контроллера (отметка {@link #HANDLER_REACHED}); запрос, отклонённый до вызова метода контроллера
 * (перехватчиком, телом, которое не разобралось или не прошло проверку), — только как неудача.
 * Отказ в доступе и запрос без входа записываются на любом маршруте — их источник не контроллер.
 * <p>
 * Чем журнал отвечает на запрос, решает одним разбором метода и шаблона пути
 * {@link UserActivityRoutes.Decision}: пишет ли, видом какого события и с каким действием. То же решение
 * читают запись просмотра и проверка покрытия маршрутов — трёх ответов на один вопрос нет. Приоритет
 * правил: готовое правило маршрута, затем стандартное событие изменения.
 * <p>
 * Журнал не читает состояние объекта вокруг контроллера: событием остаётся каждый успешный запрос
 * изменения, а разница «было — стало» в событие не попадает — для точных значений нужен факт
 * от владельца изменения. Чтение записывается как просмотр только по списку маршрутов
 * ({@link UserActivityRoutes#VIEW_ROUTES}): факт без содержимого, с числом записей и разрешёнными
 * параметрами показанного объекта; опрашиваемые состояния журнал не пишет. Каждый запрос к API
 * получает заголовок {@code X-Request-Id} — тот же идентификатор стоит в событиях этого запроса.
 * <p>
 * Повтор идемпотентной команды журнал узнаёт по признаку на запросе ({@link ActivityReplays}), который
 * ставит идемпотентный совет контрольной плоскости; обращение пишется строкой с признаком повтора.
 * Удачный вход и выход ({@code /api/auth/login}, {@code /api/auth/logout}) записываются по итогу запроса;
 * отказ входа перехватчик не пишет — его пишет служба входа, одной строкой на неудачный вход.
 * <p>
 * Тело запроса перехватчик не читает. Прочитанное конвертером тело ему оставляет совет
 * {@link ActivityDecisionBodyAdvice}: решения и направления операций — подробностями запроса,
 * идентификаторы и режимы — фактами тела ({@link ActivityRequestFacts}).
 * Текст ошибки в событии не хранится — только стабильный код.
 */
@Component
public class UserActivityHttpInterceptor implements AsyncHandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(UserActivityHttpInterceptor.class);
    /** Пакет контроллеров API: журнал записывает их вызовы без аннотаций. */
    private static final String API_CONTROLLERS = "ru.hgd.sdlc.adapters.rest";
    /** Отметка «запрос дошёл до контроллера»: её ставит {@link #HANDLER_REACHED} после всех перехватчиков. */
    private static final String HANDLER_REACHED_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".handlerReached";

    /**
     * Отметка «запрос дошёл до контроллера»: тот же журнал, последним перехватчиком цепочки. Перехватчик
     * журнал ставит первым — он видит запросы, отклонённые позднейшими перехватчиками, — поэтому отметку
     * ставит отдельная регистрация: её {@code preHandle} стоит перед разбором аргументов и вызовом контроллера.
     */
    public static final HandlerInterceptor HANDLER_REACHED = new HandlerInterceptor() {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            if (handler instanceof HandlerMethod) {
                request.setAttribute(HANDLER_REACHED_ATTRIBUTE, Boolean.TRUE);
            }
            return true;
        }
    };

    /** Дошёл ли запрос до вызова контроллера; отметка переживает асинхронную диспетчеризацию вместе с запросом. */
    static boolean reached(HttpServletRequest request) {
        return request.getAttribute(HANDLER_REACHED_ATTRIBUTE) == Boolean.TRUE;
    }
    private static final String PRINCIPAL_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".principal";
    /** Потоковый просмотр записан при открытии: завершение потока не пишет его второй раз. */
    private static final String VIEW_RECORDED_ATTRIBUTE = UserActivityHttpInterceptor.class.getName() + ".viewRecorded";
    /** Типы сущностей, у которых маршрут раздела настроек называет свою запись — саму запись, а не раздел. */
    private static final Set<String> SETTINGS_ENTITY_TYPES = Set.of(
            "mcp_server", "outbound_webhook", "run_schedule", "scm_provider", "api_key", "external_gate_adapter");
    /** Решение по предложению ассистента — как его называет тело ({@code action}) и как оно называется в событии. */
    private static final Map<String, String> ASSISTANT_DECISIONS = Map.of("accept", "accepted", "decline", "declined");
    /** Объект событий журнала о самом себе: журнал один, его имя и есть идентификатор. */
    static final String JOURNAL_ID = "user_activity";
    static final String JOURNAL_TITLE = "Activity journal";
    static final String CONVERSATION_TITLE = "conversation";
    /** Объект события ремонта каталога: каталог один, его имя и есть идентификатор. */
    static final String CATALOGUE_ID = "catalog";
    /** Объект изменения настроек, у которого нет сущности: раздел, к которому относится маршрут. */
    static final String SYSTEM_SETTINGS_TYPE = "system_settings";
    private static final String API_PREFIX = "/api/";
    private static final String SETTINGS_PREFIX = "/api/settings/";
    private static final String SETTINGS_ACTION_PREFIX = "settings.";
    private static final String ASSISTANT_CONVERSATION_TYPE = "assistant_conversation";
    private static final String ASSISTANT_PROPOSAL_TYPE = "assistant_proposal";
    private static final String ASSISTANT_REQUEST_ACTION = "assistant.request";
    private static final String ASSISTANT_DECIDED_ACTION = "assistant.proposal.decided";
    private static final String JOURNAL_LIST_ACTION = "user_activity.list";
    /** Карточка записи — своё событие доступа к журналу, отдельное от чтения списка. */
    static final String JOURNAL_CARD_ACTION = "user_activity.card";
    /** Выбор субъекта для фильтра — доступ к записям журнала: длина и отпечаток поиска, размер и состав ответа. */
    static final String JOURNAL_ACTORS_ACTION = "user_activity.actors";
    private static final String RESOURCE_VIEW_KIND = "resource";
    private static final String RUN_TYPE = "run";
    /** Сессия входа и выхода — объект события; её узнают по отпечатку токена. */
    private static final String AUTH_SESSION_TYPE = "auth_session";

    private final UserActivityRecorder recorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final ServletRequestContextAdapter contextAdapter;
    private final AccessDeniedRecorder accessDeniedRecorder;
    private final ActivityRequestQuery query;
    private final ActivityMutationEvents mutations;
    /** Метрики журнала: событие, не собранное перехватчиком; без реестра метрик — без операции. */
    private AuditMetrics metrics = new AuditMetrics();

    @Autowired(required = false)
    void metrics(AuditMetrics metrics) {
        this.metrics = metrics;
    }

    public UserActivityHttpInterceptor(UserActivityRecorder recorder,
                                       ActivityDetailsSanitizer sanitizer,
                                       AuditUserActivityProperties properties,
                                       ServletRequestContextAdapter contextAdapter,
                                       AccessDeniedRecorder accessDeniedRecorder) {
        this.recorder = recorder;
        this.sanitizer = sanitizer;
        this.contextAdapter = contextAdapter;
        this.accessDeniedRecorder = accessDeniedRecorder;
        this.query = new ActivityRequestQuery(ActivitySearchFingerprint.processLocal());
        this.mutations = new ActivityMutationEvents(sanitizer);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        // в асинхронной диспетчеризации контекст безопасности нити пуст: актёр берётся из атрибута
        // запроса, который поставлен первым проходом (потоковый ответ ассистента)
        if (request.getDispatcherType() != DispatcherType.ASYNC
                || request.getAttribute(PRINCIPAL_ATTRIBUTE) == null) {
            request.setAttribute(PRINCIPAL_ATTRIBUTE, SecurityContextHolder.getContext().getAuthentication());
        }
        String pattern = bestPattern(request);
        String method = request.getMethod();
        if (isApi(pattern)) {
            response.setHeader(ServletRequestContextAdapter.REQUEST_ID_HEADER, ServletRequestContextAdapter.requestId(request));
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        try {
            record(request, response, handler, ex);
        } catch (RuntimeException auditFailure) {
            captureFailed(request, auditFailure);
        }
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // потоковый ответ живёт минутами и завершается обрывом связи: просмотр фиксируется в момент открытия;
        // как и завершение запроса: просмотр пишет только контроллер журнала
        String pattern = bestPattern(request);
        if (handler instanceof HandlerMethod handlerMethod && journals(handlerMethod.getBeanType())) {
            UserActivityRoutes.Decision route = UserActivityRoutes.decide(request.getMethod(), pattern);
            if (route.view()) {
                try {
                    request.setAttribute(VIEW_RECORDED_ATTRIBUTE, true);
                    recordView(request, route, pattern, response.getStatus(), null);
                } catch (RuntimeException auditFailure) {
                    captureFailed(request, auditFailure);
                }
            }
        }
    }

    /** Событие запроса не собрано: потеря сосчитана; путь маскируется — в нём бывает токен. */
    private void captureFailed(HttpServletRequest request, RuntimeException auditFailure) {
        metrics.captured(false);
        metrics.dropped(AuditMetrics.HTTP_CAPTURE_FAILED);
        log.warn("user_activity_http_record_failed method={} uri={}",
                request.getMethod(), sanitizer.sanitizeValue(request.getRequestURI()), LogFailures.safe(auditFailure));
    }

    private void record(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return;
        }
        String method = request.getMethod();
        String pattern = bestPattern(request);
        int status = response.getStatus();
        if (UserActivityRoutes.isExternalGateCallback(method, pattern) && status >= 400) {
            // маршрут открыт без входа: запрос отклонён проверкой токена или состояния, актёра нет
            accessDeniedRecorder.recordAnonymousDenied(request, pattern, status);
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
        // дальше — действия контроллеров журнала
        if (!journals(handlerMethod.getBeanType())) {
            return;
        }
        // до вызова контроллера запрос не дошёл (его отклонил перехватчик, стоящий позже отметки):
        // записывается только неудача; успех без вызова метода — не действие
        if (!reached(request) && status < 400 && failure == null) {
            return;
        }
        if (UserActivityRoutes.isAuth(method, pattern)) {
            recordAuth(request, status, failure);
            return;
        }
        // одно решение на запрос: пишет ли журнал этот маршрут, видом какого события и с каким действием
        UserActivityRoutes.Decision route = UserActivityRoutes.decide(method, pattern);
        if (!route.journaled()) {
            return;
        }
        if (route.kind() == UserActivityRoutes.Kind.JOURNAL_ACCESS) {
            recordJournalAccess(request, status, failure);
            return;
        }
        if (route.view()) {
            // отказ доступа записан выше, 4xx — не просмотр; неудачное чтение видно только по ошибке сервера;
            // поток записан при открытии: завершение потока не пишет его второй раз
            if (request.getAttribute(VIEW_RECORDED_ATTRIBUTE) == null && (status < 400 || status >= 500)) {
                recordView(request, route, pattern, status, failure);
            }
            return;
        }
        // повтор идемпотентной команды вернул сохранённый ответ: обращение пишется, повтор помечен. Отказ
        // (другое тело под тем же ключом, команда ещё выполняется, отказ в доступе) — не повтор
        if (ActivityReplays.recognized(request) && status < 400 && failure == null
                && ActivityStreamOutcome.failure(request) == null) {
            contextAdapter.addDetails(Map.of("replay", true));
        }
        // проверка связи с адаптером отвечает 200 и при отказе: исход называет только тело ответа;
        // пока тело его не назвало, событие не пишется
        ActivityResponseFacts.ConnectionTest connectionTest = route.connectionTest()
                ? ActivityResponseFacts.connectionTest(request) : null;
        if (route.connectionTest() && status < 400 && connectionTest == null) {
            return;
        }
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        Map<String, String> variables = UserActivityRoutes.uriVariables(request);
        UUID pathProjectId = ActivityRequestFacts.uuid(UserActivityRoutes.projectId(variables));
        boolean succeeded = status < 400 && failure == null;
        // определение команды меняет администратор: как её состав и роли, оно видно отбором по типам администратора
        boolean accountManagement = UserActivityRoutes.isAccountManagement(method, pattern);
        boolean teamManagement = UserActivityRoutes.isTeamManagement(method, pattern);
        var record = UserActivityRecord.builder()
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .projectId(pathProjectId)
                .result(result(failure, status))
                .errorCode(ActivityErrorCodes.of(failure, status))
                .context(contextAdapter.of(request, status));
        if (!actor.keyFacts().isEmpty()) {
            ActivityRequestDetails.add(request, actor.keyFacts());
        }
        switch (route.kind()) {
            case MUTATION -> {
                mutations.event(request, route.action(), method, pattern, status, accountManagement,
                        teamManagement, succeeded, record);
            }
            case SETTINGS -> {
                settingsEvent(request, method, pattern, variables, record, sanitizer);
            }
            // команда узлу — действие без «ничего не изменилось»: неудача тоже остаётся строкой
            case WORKER_OPERATION -> workerOperationEvent(request, route.action(), record);
            case ASSISTANT_REQUEST -> assistantRequestEvent(request, pattern, variables, record);
            case ASSISTANT_DECIDED -> assistantDecidedEvent(request, pattern, variables, record);
            case JOURNAL_ACCESS, SKIP -> { }
            // вход и выход записаны выше, до правила изменений
            case AUTH_LOGIN, AUTH_LOGOUT -> { }
        }
        // отказ проверки связи пришёл с ответом 200: событие становится неудачей — с разрешённым кодом причины,
        // без текста отказа (в нём бывает адрес внешней системы)
        if (connectionTest != null && !connectionTest.ok() && succeeded) {
            record.result(ActivityResult.FAILURE).errorCode(connectionTest.code());
        }
        // потоковый вызов отвечает 200, а исход называет терминальная строка потока (вопрос ассистенту по гейту)
        UserActivityRecord journalRecord = record.build();
        if ((journalRecord.getResult() == null || journalRecord.getResult() == ActivityResult.SUCCESS)
                && ActivityStreamOutcome.failure(request) instanceof ActivityStreamOutcome.Error streamError) {
            record.result(ActivityResult.FAILURE).errorCode(streamError.code());
        }
        recorder.recordAfterRequest(record.build());
    }

    /**
     * Вход и выход по паролю — по итогу запроса. Отказ входа пишет служба входа ({@code LoginRejected}),
     * отклонённое тело — совет контроллера: перехватчик не даёт отказу входа второй строки. Актёр входа —
     * вошедшая учётная запись из ответа, актора у запроса без токена нет. Сессию события узнают по отпечатку
     * токена: сам токен — секрет. Пароля и текста ответа в событии нет.
     */
    private void recordAuth(HttpServletRequest request, int status, Throwable failure) {
        boolean login = UserActivityRoutes.AUTH_LOGIN.equals(bestPattern(request));
        boolean succeeded = status < 400 && failure == null;
        if (login && !succeeded) {
            return;
        }
        Actor actor = login ? loggedInAccount(request) : actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        String token = login ? ActivityResponseFacts.loginToken(request) : bearer(request.getHeader("Authorization"));
        recorder.recordAfterRequest(UserActivityRecord.builder()
                .type(login ? UserActivityType.LOGIN : UserActivityType.LOGOUT)
                .action(login ? AuthActivity.LOGIN : AuthActivity.LOGOUT)
                .userId(actor.userId())
                .displayName(actor.displayName())
                .authMethod(AuthenticationTrace.SESSION)
                .entityType(AUTH_SESSION_TYPE)
                .entityId(token == null ? null : CredentialFingerprint.token(token))
                .result(result(failure, status))
                .errorCode(ActivityErrorCodes.of(failure, status))
                .context(contextAdapter.of(request, status))
                .build());
    }

    private static Actor loggedInAccount(HttpServletRequest request) {
        String username = ActivityResponseFacts.loggedInUsername(request);
        return username == null ? null : new Actor(username, null, null);
    }

    /** Токен сессии из заголовка {@code Authorization: Bearer …}; null — заголовка или схемы нет. */
    private static String bearer(String authorization) {
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                ? authorization.substring(7).trim() : null;
    }

    /** Исход события: отказ в доступе — DENIED, прочий ответ с ошибкой — FAILURE. */
    private static ActivityResult result(Throwable failure, int status) {
        if (failure instanceof ForbiddenException || status == 403) {
            return ActivityResult.DENIED;
        }
        return status >= 400 ? ActivityResult.FAILURE : ActivityResult.SUCCESS;
    }

    /**
     * Сохранение настроек. Объект события — сущность, названная в пути либо в ответе создания, если
     * у маршрута настроек есть такая сущность (сервер MCP, провайдер хранилища, ключ API, запись
     * расписания); иначе — раздел настроек, к которому относится маршрут. Что именно поменялось,
     * журнал не знает: в деталях — разрешённые поля тела запроса и факты, которые оставил код запроса.
     */
    private static void settingsEvent(HttpServletRequest request, String method, String pattern, Map<String, String> variables,
                                      UserActivityRecord.UserActivityRecordBuilder record, ActivityDetailsSanitizer sanitizer) {
        String routeEntity = UserActivityRoutes.entityType(pattern);
        String entityId = firstNonNull(UserActivityRoutes.entityId(pattern, variables), ActivityResponseFacts.createdId(request));
        boolean owned = SETTINGS_ENTITY_TYPES.contains(routeEntity) && entityId != null;
        String action = SETTINGS_ACTION_PREFIX + UserActivityRoutes.action(method, pattern.substring(SETTINGS_PREFIX.length()));
        if (owned) {
            record.entityType(routeEntity).entityId(entityId);
            record.action(UserActivityRoutes.namedAction(method, pattern, action, ActivityRequestDetails.snapshot(request)));
        } else {
            String section = UserActivityRoutes.settingsSection(pattern);
            record.entityType(SYSTEM_SETTINGS_TYPE).entityId(section).entityTitle(section).action(action);
        }
        record.type(UserActivityType.ADMIN_SETTINGS_CHANGED)
                .details(ActivityRequestDetails.withBodyFacts(request, new LinkedHashMap<>(), sanitizer));
    }

    private static void workerOperationEvent(HttpServletRequest request, String action,
                                              UserActivityRecord.UserActivityRecordBuilder record) {
        String workerId = ActivityRequestDetails.snapshot(request).get("worker_id") instanceof String id ? id : null;
        record.type(UserActivityType.ADMIN_SETTINGS_CHANGED)
                .action(action)
                .entityType(UserActivityRoutes.WORKER)
                .entityId(workerId)
                .entityTitle(workerId)
                .details(ActivityRequestDetails.merged(request, new LinkedHashMap<>()));
    }

    private void assistantRequestEvent(HttpServletRequest request, String pattern, Map<String, String> variables,
                                              UserActivityRecord.UserActivityRecordBuilder record) {
        // заголовок беседы вводит пользователь: объект назван родовым словом, событие ищется
        // по идентификатору беседы из пути. Текст вопроса и ответ журнал не читает; о чём спросили —
        // говорят параметры хода, которые совет снял с тела (экран, модель, объекты)
        record.type(UserActivityType.ASSISTANT_REQUEST)
                .action(ASSISTANT_REQUEST_ACTION)
                .entityType(ASSISTANT_CONVERSATION_TYPE)
                .entityId(variables.get("id"))
                .entityTitle(CONVERSATION_TITLE);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("stream", pattern.endsWith("/stream"));
        record.details(ActivityRequestDetails.withBodyFacts(request, details, sanitizer));
        // ответ 200, а исход хода называет терминальная строка потока: её код оставлен в запросе
        streamFailure(request, record);
    }

    /**
     * Решение по предложению ассистента. Объект — предложение из пути; само решение ({@code accept},
     * {@code decline}) называет тело запроса, его снимает совет. Статус предложения журнал не читает.
     */
    private static void assistantDecidedEvent(HttpServletRequest request, String pattern, Map<String, String> variables,
                                              UserActivityRecord.UserActivityRecordBuilder record) {
        record.type(UserActivityType.ASSISTANT_DECIDED)
                .action(ASSISTANT_DECIDED_ACTION)
                .entityType(ASSISTANT_PROPOSAL_TYPE)
                .entityId(variables.get("id"));
        Map<String, Object> details = ActivityRequestDetails.merged(request, new LinkedHashMap<>());
        if (details.get("decision") instanceof String decision && ASSISTANT_DECISIONS.get(decision) instanceof String named) {
            // заголовок объекта — решение в прошедшем времени: accepted, declined
            record.entityTitle(named);
            details.put("decision", named);
        }
        record.details(details);
    }

    /** Ответ 200, а исход называет терминальная строка потока: событие становится неудачей с её кодом. */
    private static void streamFailure(HttpServletRequest request, UserActivityRecord.UserActivityRecordBuilder record) {
        if (ActivityStreamOutcome.failure(request) instanceof ActivityStreamOutcome.Error error) {
            record.result(ActivityResult.FAILURE).errorCode(error.code());
        }
    }

    /**
     * Какие записи список показал: идентификаторы последних {@value AuditJournalDefaults.Sanitizer#MAX_SHOWN_IDS} —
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
        String shape = UserActivityRoutes.shape(bestPattern(request));
        // карточка записи — своё событие доступа: названа номером прочитанной строки, без её содержимого
        boolean card = UserActivityRoutes.JOURNAL_CARD.equals(shape);
        Map<String, Object> details = new LinkedHashMap<>();
        if (card) {
            putIfNotNull(details, "event_seq", cardSeq(request));
        } else {
            query.putJournalFilters(request, details);
            // страница по номеру или по курсору: сам курсор и номер в событии не хранятся, хранится факт страницы
            ActivityRequestQuery.putJournalWindow(request, details);
        }
        putIfNotNull(details, "records_number", ActivityResponseFacts.recordsNumber(request));
        if (ActivityRequestQuery.furtherPage(request)) {
            details.put("next_page", true);
        }
        nameShown(details, ActivityResponseFacts.recordsNumber(request), ActivityResponseFacts.shownIds(request),
                ActivityResponseFacts.shownLists(request));
        details.putAll(ActivityRequestDetails.snapshot(request));
        recorder.recordAfterRequest(journalEvent(actor, request, status, failure)
                .type(UserActivityType.JOURNAL_ACCESSED)
                .action(card ? JOURNAL_CARD_ACTION
                        : UserActivityRoutes.JOURNAL_ACTORS.equals(shape) ? JOURNAL_ACTORS_ACTION : JOURNAL_LIST_ACTION)
                .details(details)
                .build());
    }

    /** Номер строки, чья карточка открыта, — из пути; null — в пути не номер (такой запрос отвечает «не найдено»). */
    private static Long cardSeq(HttpServletRequest request) {
        String value = UserActivityRoutes.uriVariables(request).get(UserActivityController.CARD_VARIABLE);
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    /** Просмотр — факт без содержимого: какой объект, вид, число записей и чем он задан. */
    private void recordView(HttpServletRequest request, UserActivityRoutes.Decision route, String pattern, int status,
                            Throwable failure) {
        Actor actor = actor(request.getAttribute(PRINCIPAL_ATTRIBUTE));
        if (actor == null) {
            return;
        }
        Map<String, String> variables = UserActivityRoutes.uriVariables(request);
        String action = route.action();
        String viewKind = UserActivityRoutes.viewKind(pattern);
        String section = UserActivityRoutes.viewSection(pattern);
        // запуск назван по шаблону пути, а не «последней переменной»: у вложенного маршрута последняя бывает не запуском
        String runVariable = UserActivityRoutes.runIdVariable(pattern);
        String runId = UserActivityRoutes.runId(pattern, variables);
        String entityType = runId != null ? RUN_TYPE : UserActivityRoutes.entityType(pattern);
        String entityId = runId != null ? runId : UserActivityRoutes.entityId(pattern, variables);
        // список — не одна запись, а раздел маршрута: он и называет объект просмотра
        String objectId = entityId != null ? entityId : section;
        // что именно открыли внутри запуска: событие аудита, версия артефакта
        Map<String, String> nested = new LinkedHashMap<>();
        for (Map.Entry<String, String> variable : variables.entrySet()) {
            if (!variable.getKey().equals(runVariable) && !"projectId".equalsIgnoreCase(variable.getKey())
                    && variable.getValue() != null) {
                nested.put(variable.getKey(), variable.getValue());
            }
        }
        Integer records = ActivityResponseFacts.recordsNumber(request);
        List<String> shown = ActivityResponseFacts.shownIds(request);
        UUID projectId = ActivityRequestFacts.uuid(UserActivityRoutes.projectId(variables));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("view_kind", viewKind);
        details.putAll(actor.keyFacts());
        if (!actor.keyFacts().isEmpty()) {
            var revision = ActivityRequestFacts.uuid(variables.get("artifactVersionId"));
            if (revision != null) details.put("artifact_version_id", revision.toString());
        }
        if (!RESOURCE_VIEW_KIND.equals(viewKind)) {
            details.put("section", section);
        }
        if (runId != null) {
            details.put("run_id", entityId);
            nested.forEach((name, value) -> details.put(ActivityRequestFacts.snakeCase(name), value));
        }
        putIfNotNull(details, "records_number", records);
        // чем задан показанный объект — разрешённые параметры запроса
        Map<String, Object> queryDetails = query.of(request);
        if (!queryDetails.isEmpty()) {
            details.put("query", queryDetails);
        }
        nameShown(details, records, shown, ActivityResponseFacts.shownLists(request));
        var view = journalEvent(actor, request, status, failure)
                .type(UserActivityType.USER_VIEW)
                .action(action)
                .entityType(entityType)
                .entityId(objectId)
                .entityTitle(entityId == null ? section : null)
                .projectId(projectId)
                .result(status >= 500 ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .details(details);
        recorder.recordAfterRequest(view.build());
    }

    /**
     * Строка события с актёром, исходом и контекстом запроса; тип и действие называет вызывающий.
     * Объект по умолчанию — сам журнал; просмотр заменяет его показанной сущностью.
     */
    private UserActivityRecord.UserActivityRecordBuilder journalEvent(Actor actor, HttpServletRequest request,
                                                                      int status, Throwable failure) {
        return UserActivityRecord.builder()
                .userId(actor.userId())
                .displayName(actor.displayName())
                .onBehalfOf(actor.onBehalfOf())
                .entityType(JOURNAL_ID)
                .entityId(JOURNAL_ID)
                .entityTitle(JOURNAL_TITLE)
                .result(result(failure, status))
                .errorCode(ActivityErrorCodes.of(failure, status))
                .context(contextAdapter.of(request, status));
    }

    private Actor actor(Object principal) {
        if (principal instanceof Authentication authentication) {
            if (authentication.getPrincipal() instanceof User user) {
                return new Actor(user.getUsername(), user.getDisplayName(), null);
            }
            if (authentication.getPrincipal() instanceof ApiKeyPrincipal apiKey) {
                var credential = CredentialIdentifier.apiKey(apiKey);
                Map<String, Object> facts = new LinkedHashMap<>();
                credential.addFacts(facts);
                return new Actor(credential.userId(), null, credential.onBehalfOf(), facts);
            }
        }
        return null;
    }

    /**
     * Записывает ли журнал вызовы этого класса контроллера: только класс в пакете {@code ru.hgd.sdlc.adapters.rest}
     * с {@code @RestController}/{@code @Controller}. Контроллеры вне пакета — рабочий узел, статические файлы
     * интерфейса — журнал не ведёт; тест покрытия перечисляет их явно. Тем же правилом руководствуется
     * совет тела, читая факты.
     */
    public static boolean journals(Class<?> controller) {
        Class<?> type = ClassUtils.getUserClass(controller);
        return type.getName().startsWith(API_CONTROLLERS + ".")
                && (AnnotatedElementUtils.hasAnnotation(type, RestController.class)
                || AnnotatedElementUtils.hasAnnotation(type, Controller.class));
    }

    private static void putIfNotNull(Map<String, Object> details, String key, Object value) {
        if (value != null) {
            details.put(key, value);
        }
    }

    private static String firstNonNull(String preferred, String fallback) {
        return preferred != null ? preferred : fallback;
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

    private record Actor(String userId, String displayName, String onBehalfOf, Map<String, Object> keyFacts) {
        Actor(String userId, String displayName, String onBehalfOf) {
            this(userId, displayName, onBehalfOf, Map.of());
        }
    }
}

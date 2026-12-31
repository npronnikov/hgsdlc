package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.auth.AccessDeniedJournal;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AuthActivity;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.LogFailures;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Отказ в доступе — событие журнала на любом запросе, включая чтение. Одна точка для трёх
 * мест, где появляется 403: в контроллере или сервисе (тогда перехватчик передаёт исключение),
 * в матчитере адресов security-цепочки и в фильтре аудитора (тогда маршрут неизвестен —
 * остаётся путь запроса). Четвёртое место — запрос, который отклонён межсетевым экраном
 * security-цепочки: он не доходит до аутентификации; если запрос нёс действующий вход, событие
 * относит отказ к нему (учётные данные читаются, ничего не меняя), иначе оно анонимно, а повторы
 * с одного адреса по одной причине сливаются по окну. Ответ 401 событием здесь не является.
 * Один запрос — одно событие: несколько точек могут увидеть один и тот же отказ.
 * <p>
 * Код отказа стабильный и не зависит от класса исключения: {@code access_denied_role} — проверка
 * назвала нехватившую роль, {@code access_denied_foreign_object} — объект есть, но в другой
 * команде, {@code access_denied} — прочие отказы, {@code request_rejected} — запрос отклонён
 * экраном. Ключ {@code required_role} пишется всегда: роль, которой не хватило, либо прямое
 * «проверка роль не называет», «доступ на уровне объекта» или «маршрут закрыт для всех» —
 * отсутствие ключа не приходится толковать.
 */
@Component
public class AccessDeniedRecorder implements AccessDeniedJournal {

    private static final Logger log = LoggerFactory.getLogger(AccessDeniedRecorder.class);
    static final String CODE_DENIED = AuthActivity.DENIED;
    static final String CODE_ROLE = AuthActivity.DENIED_ROLE;
    static final String CODE_FOREIGN_OBJECT = AuthActivity.DENIED_FOREIGN_OBJECT;
    /** Тип сущности отклонённого вызова: гейт, к которому шёл колбэк. */
    static final String EXTERNAL_GATE = AuthActivity.EXTERNAL_GATE;
    /** Запрос не дошёл до проверки прав: его отбросил межсетевой экран security-цепочки. */
    static final String CODE_REJECTED = AuthActivity.REQUEST_REJECTED;
    /** {@code required_role}, когда проверка на уровне объекта роли не называет: доступ решает команда, а не роль. */
    public static final String REQUIRED_ROLE_OBJECT_LEVEL = "n/a (object-level access)";
    /** {@code required_role} маршрута, закрытого для всех: роли, которая открыла бы его, нет. */
    public static final String REQUIRED_ROLE_DENY_ALL = "none (deny-all route)";
    /** {@code required_role}, когда отказ назван, а роль — нет (безопасность метода, ручная проверка в службе). */
    static final String REQUIRED_ROLE_NOT_NAMED = "n/a (check names no role)";
    /** {@code required_role} колбэка внешнего гейта: маршрут открыт, вход в него — токен адаптера, а не роль. */
    static final String REQUIRED_ROLE_CALLBACK_TOKEN = "n/a (callback token)";
    private static final String REQUIRED_ROLE = "required_role";
    private static final String HANDLER = "handler";
    /** Отказ записан после того, как запрос уже отклонён: вход в нём опознан по заголовку, а не фильтром. */
    static final String IDENTIFIED_AFTER_REJECTION = "identified_after_rejection";
    private static final String RECORDED_ATTRIBUTE = AccessDeniedRecorder.class.getName() + ".recorded";

    private final UserActivityRecorder recorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final ServletRequestContextAdapter contextAdapter;
    /** null — повторы отклонённых экраном запросов не сливаются, каждое событие пишется отдельно. */
    private final AuthEventCoalescer coalescer;
    /** null — отклонённый экраном запрос всегда анонимен. */
    private final CredentialIdentifier identifier;

    public AccessDeniedRecorder(UserActivityRecorder recorder,
                                ActivityDetailsSanitizer sanitizer,
                                ServletRequestContextAdapter contextAdapter) {
        this(recorder, sanitizer, contextAdapter, (AuthEventCoalescer) null, (CredentialIdentifier) null);
    }

    @Autowired
    public AccessDeniedRecorder(UserActivityRecorder recorder,
                                ActivityDetailsSanitizer sanitizer,
                                ServletRequestContextAdapter contextAdapter,
                                ObjectProvider<AuthEventCoalescer> coalescer,
                                ObjectProvider<CredentialIdentifier> identifier) {
        this(recorder, sanitizer, contextAdapter, coalescer.getIfAvailable(), identifier.getIfAvailable());
    }

    /** Необязательные участники: у роли, где их нет, событие отказа пишется без них. */
    AccessDeniedRecorder(UserActivityRecorder recorder,
                                 ActivityDetailsSanitizer sanitizer,
                                 ServletRequestContextAdapter contextAdapter,
                                 AuthEventCoalescer coalescer,
                                 CredentialIdentifier identifier) {
        this.recorder = recorder;
        this.sanitizer = sanitizer;
        this.contextAdapter = contextAdapter;
        this.coalescer = coalescer;
        this.identifier = identifier;
    }

    public void recordDenied(HttpServletRequest request, int statusCode, Throwable failure) {
        recordDenied(request, statusCode, failure, null);
    }

    /** {@code requiredRole} — роль, которой не хватило, когда проверка знает её, но не бросает исключение. Текст отказа журнал не хранит. */
    @Override
    public void recordDenied(HttpServletRequest request, int statusCode, String reason, String requiredRole) {
        recordDenied(request, statusCode, (Throwable) null, requiredRole);
    }

    private void recordDenied(HttpServletRequest request, int statusCode, Throwable failure, String requiredRole) {
        if (!firstSight(request)) {
            return;
        }
        Object patternAttribute = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        denied(request, statusCode, failure, patternAttribute == null ? null : patternAttribute.toString(), requiredRole);
    }

    /**
     * Отказ по этому запросу ещё никто не записывал. Флаг ставится до записи: ошибка журнала не должна
     * давать второй попытки тому же запросу.
     */
    private static boolean firstSight(HttpServletRequest request) {
        boolean recorded = request.getAttribute(RECORDED_ATTRIBUTE) == Boolean.TRUE;
        request.setAttribute(RECORDED_ATTRIBUTE, true);
        return !recorded;
    }

    /**
     * Запрос, который отклонён межсетевым экраном security-цепочки: обходная запись пути,
     * служебные символы в адресе. Экран срабатывает до аутентификации и подбора обработчика,
     * поэтому известны только метод и путь — и вход, который нёс заголовок:
     * действующие учётные данные опознаются чтением, и отказ относится к их владельцу.
     */
    public void recordRejected(HttpServletRequest request, int statusCode) {
        if (!firstSight(request)) {
            return;
        }
        try {
            CredentialIdentifier.Identified who = identify(request);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("resource", request.getRequestURI());
            if (who != null) {
                details.put(IDENTIFIED_AFTER_REJECTION, true);
                if (who.apiKey() != null) {
                    who.apiKey().addFacts(details);
                }
            }
            ActivityRequestContext context = contextOf(request, statusCode, who);
            UserActivityRecord record = UserActivityRecord.builder()
                    .type(UserActivityType.ACCESS_DENIED)
                    .action("http." + UserActivityRoutes.httpVerb(request.getMethod()))
                    // актёр задан явно: пустое имя журнал взял бы из контекста нити, а запрос до аутентификации не дошёл
                    .userId(who == null ? UserActivityRecord.ANONYMOUS : who.userId())
                    .displayName(who == null ? UserActivityRecord.ANONYMOUS : who.displayName())
                    .onBehalfOf(who == null ? null : who.onBehalfOf())
                    .result(ActivityResult.DENIED)
                    .errorCode(CODE_REJECTED)
                    .details(details)
                    .context(context)
                    .build();
            if (coalescer == null || !coalescer.isEnabled()) {
                recorder.recordAfterRequest(record);
            } else {
                // экран дешевле любой проверки: поток отклонённых запросов с одного адреса — одна строка за окно
                coalescer.offer("request-rejected|" + context.ip() + "|"
                        + (who == null ? UserActivityRecord.ANONYMOUS : who.userId()), record);
            }
        } catch (RuntimeException auditFailure) {
            // ответ за экраном уже дан; ошибка журнала не должна его трогать
            log.warn("user_activity_request_rejected_record_failed uri={}", maskedPath(request),
                    LogFailures.safe(auditFailure));
        }
    }

    /**
     * Запрос по открытому маршруту, отклонённый проверкой в службе: входа у актёра нет — авторизация
     * здесь токеном, который проверяет служба, и любой её отказ — попытка снаружи. Ответ клиенту
     * уже дан; известны маршрут и код состояния.
     */
    public void recordAnonymousDenied(HttpServletRequest request, String pattern, int statusCode) {
        if (!firstSight(request)) {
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
            // вход сюда — токеном адаптера, а не ролью: ключ required_role пишется и здесь
            details.put(REQUIRED_ROLE, REQUIRED_ROLE_CALLBACK_TOKEN);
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
                    .result(ActivityResult.DENIED)
                    .errorCode(code)
                    .details(details)
                    .context(contextAdapter.of(request, statusCode));
            if (coalescer == null || !coalescer.isEnabled()) {
                recorder.recordAfterRequest(record.build());
            } else {
                // маршрут открыт без входа: поток отвергнутых колбэков с одного адреса — одна строка за окно,
                // иначе аноним заливает журнал, как и подбором ключей
                UserActivityRecord denied = record.build();
                coalescer.offer("gate-callback|" + denied.getContext().ip() + '|' + code, denied);
            }
        } catch (RuntimeException auditFailure) {
            // ответ уже отправлен; ошибка журнала не должна его трогать
            log.warn("user_activity_anonymous_denied_record_failed uri={}", maskedPath(request),
                    LogFailures.safe(auditFailure));
        }
    }

    /** Вход, который нёс отклонённый запрос, или null: вход в контексте нити — не актёр, экран сработал до фильтров. */
    private CredentialIdentifier.Identified identify(HttpServletRequest request) {
        if (identifier == null) {
            return null;
        }
        try {
            return identifier.identify(request).orElse(null);
        } catch (RuntimeException lookupFailure) {
            // атрибуция отказа — лучшее усилие: событие остаётся анонимным; сбой назван кодом, без текста
            log.debug("user_activity_rejection_identity_failed error={}", LogFailures.code(lookupFailure));
            return null;
        }
    }

    /** Контекст запроса; для опознанного входа — с его сессией и способом входа, которых фильтры не поставили. */
    private ActivityRequestContext contextOf(HttpServletRequest request, int statusCode,
                                             CredentialIdentifier.Identified who) {
        ActivityRequestContext context = contextAdapter.of(request, statusCode);
        if (who == null) {
            return context;
        }
        return new ActivityRequestContext(context.ip(), context.userAgent(), context.httpMethod(), context.httpPath(),
                context.requestId(), statusCode, who.sessionId(), who.authMethod(), context.upstreamRequestId());
    }

    /** Метод контроллера, до которого дошёл запрос: {@code Контроллер#метод}. */
    private static String handlerOf(HttpServletRequest request) {
        return request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod handler
                ? handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName() : null;
    }

    /**
     * Отказ по этому запросу запишет тот, кто знает ответ клиента, — остальные точки захвата
     * его пропускают. Запись — {@link #recordClaimed}.
     */
    public void claim(HttpServletRequest request) {
        request.setAttribute(RECORDED_ATTRIBUTE, true);
    }

    /** Не записанные повторы отклонённых экраном запросов — в очередь писателя (остановка экземпляра, тесты). */
    void flush() {
        if (coalescer != null) {
            coalescer.flush();
        }
    }

    /** Отказ на известном маршруте с тем кодом, который получил клиент: для занявшего запрос через {@link #claim}. */
    public void recordClaimed(HttpServletRequest request, String pattern, int statusCode, Throwable failure) {
        denied(request, statusCode, failure, pattern, null);
    }

    private void denied(HttpServletRequest request, int statusCode, Throwable failure, String pattern,
                        String requiredRole) {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            String userId = null;
            String displayName = null;
            String onBehalfOf = null;
            Map<String, Object> details = new LinkedHashMap<>();
            if (authentication != null && authentication.getPrincipal() instanceof User user) {
                userId = user.getUsername();
                displayName = user.getDisplayName();
            } else if (authentication != null && authentication.getPrincipal() instanceof ApiKeyPrincipal apiKey) {
                var key = CredentialIdentifier.apiKey(apiKey);
                userId = key.userId();
                onBehalfOf = key.onBehalfOf();
                key.addFacts(details);
            }
            if (userId == null) {
                return;
            }
            String code = CODE_DENIED;
            if (failure instanceof ForeignObjectDeniedException) {
                code = CODE_FOREIGN_OBJECT;
                requiredRole = REQUIRED_ROLE_OBJECT_LEVEL;
            } else if (failure instanceof ForbiddenException forbidden && forbidden.getRequiredRole() != null) {
                code = CODE_ROLE;
                requiredRole = forbidden.getRequiredRole();
            } else if (requiredRole != null && !REQUIRED_ROLE_DENY_ALL.equals(requiredRole)) {
                // проверка назвала недостающую роль, не бросая исключения (матчитер адреса, фильтр аудитора):
                // отбор по коду не должен недосчитывать такие отказы
                code = CODE_ROLE;
            }
            String method = request.getMethod();
            Map<String, String> variables = UserActivityRoutes.uriVariables(request);
            String entityType = null;
            String entityId = null;
            UUID projectId = pattern == null ? null : uuid(UserActivityRoutes.projectId(variables));
            if (pattern != null) {
                entityType = UserActivityRoutes.entityType(pattern);
                entityId = UserActivityRoutes.entityId(pattern, variables);
                // список или создание вложенного ресурса проекта не имеют своего идентификатора: отказ — в проекте
                if (entityId == null && projectId != null) {
                    entityType = "project";
                    entityId = projectId.toString();
                }
            }
            // у запуска и гейта в пути проекта нет, а отказ к проекту относится
            UUID eventProjectId = projectId;
            details.put("resource", pattern != null ? pattern : request.getRequestURI());
            // ключ пишется всегда: пустого значения читателю толковать не приходится
            details.put(REQUIRED_ROLE, requiredRole != null ? requiredRole : REQUIRED_ROLE_NOT_NAMED);
            String handler = handlerOf(request);
            if (handler != null) {
                details.put(HANDLER, handler);
            }
            recorder.recordAfterRequest(UserActivityRecord.builder()
                    .type(UserActivityType.ACCESS_DENIED)
                    .action(pattern != null ? UserActivityRoutes.action(method, pattern)
                            : "http." + UserActivityRoutes.httpVerb(method))
                    .userId(userId)
                    .displayName(displayName)
                    .onBehalfOf(onBehalfOf)
                    .entityType(entityType)
                    .entityId(entityId)
                    .projectId(eventProjectId)
                    .result(ActivityResult.DENIED)
                    .errorCode(code)
                    .details(details)
                    .context(contextAdapter.of(request, statusCode))
                    .build());
        } catch (RuntimeException auditFailure) {
            // отказ в доступе уже отправлен; ошибка журнала не должна трогать ответ
            log.warn("user_activity_access_denied_record_failed uri={}", maskedPath(request),
                    LogFailures.safe(auditFailure));
        }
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

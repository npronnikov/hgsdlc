package ru.hgd.sdlc.adapters.http.auth;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.AuthActivity;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * События журнала действий, которые пишут фильтры и обработчики security-цепочки: запрос по API-ключу,
 * предъявленные и отвергнутые учётные данные, запрос без входа. Одна точка для них всех: событие
 * собирается одинаково, повторы сливаются по окну, ошибка журнала никогда не касается ответа клиенту.
 * Код ответа берётся настоящий — событие уходит в журнал после обработки запроса.
 * <p>
 * Реализует общий порт security-цепочки {@link AuthenticationEvents}: цепочка сообщает ему обо всём,
 * что видит при установлении личности, не зная журнала. Без журнала (роль worker) слушателя у порта
 * нет, и фильтры собираются с null. Отказы в доступе на уровне цепочки и вход по токену провайдера
 * журнал передаёт своим же точкам записи — контракты между классами журнала, не общие порты.
 * <p>
 * Предъявленное значение (ключ, токен) в событии заменено отпечатком. События отклонённых учётных
 * данных — те же {@code LOGIN_FAILED}, что и неудачный вход по паролю: подбор и повторное
 * использование отозванного не должны проходить бесследно.
 */
public final class AuthJournal implements AuthenticationEvents {

    private static final Logger log = LoggerFactory.getLogger(AuthJournal.class);

    /** Код отказа, когда ключ API предъявлен в схеме Bearer. */
    static final String WRONG_SCHEME = "wrong_scheme";
    static final String ERROR_UNKNOWN_SESSION = "unknown_session_token";
    static final String ERROR_ACCOUNT_DISABLED = "account_disabled";

    /** null — журнал в этом контексте не ведётся. */
    private final UserActivityRecorder recorder;
    /** null — журнал в этом контексте не ведётся. */
    private final ServletRequestContextAdapter contextAdapter;
    /** null — повторы не сливаются, каждое событие пишется отдельно. */
    private final AuthEventCoalescer coalescer;
    /** null — отказы в доступе на уровне цепочки этому журналу не видны (ручная сборка). */
    private final AccessDeniedJournal denied;
    /** null — вход по токену внешнего провайдера этому журналу не виден (ручная сборка). */
    private final ProviderLoginJournal providerLogin;

    public AuthJournal(UserActivityRecorder recorder, ServletRequestContextAdapter contextAdapter,
                       AuthEventCoalescer coalescer) {
        this(recorder, contextAdapter, coalescer, null, null);
    }

    public AuthJournal(UserActivityRecorder recorder, ServletRequestContextAdapter contextAdapter,
                       AuthEventCoalescer coalescer, AccessDeniedJournal denied, ProviderLoginJournal providerLogin) {
        this.recorder = recorder;
        this.contextAdapter = contextAdapter;
        this.coalescer = coalescer;
        this.denied = denied;
        this.providerLogin = providerLogin;
    }

    /** Журнал в этом контексте не собран (урезанные security-конфигурации) — ничего не пишем. */
    public boolean isEnabled() {
        return recorder != null && contextAdapter != null;
    }

    // ---------- то, что журнал передаёт своим же точкам записи ----------

    /** Способ входа запроса: след в атрибутах запроса, его берёт в контекст каждое событие журнала. */
    @Override
    public void recognized(HttpServletRequest request, String method, UUID sessionId) {
        AuthenticationTrace.mark(request, method, sessionId);
    }

    @Override
    public void accessDenied(HttpServletRequest request, int status, String reason, String requiredRole) {
        if (denied != null) {
            denied.recordDenied(request, status, reason, requiredRole);
        }
    }

    @Override
    public boolean firstRequest(Jwt jwt) {
        return providerLogin != null && providerLogin.firstRequest(jwt);
    }

    @Override
    public void loggedIn(Object user, Jwt jwt, HttpServletRequest request, int status) {
        if (providerLogin != null) {
            providerLogin.loggedIn(user, jwt, request, status);
        }
    }

    /**
     * Пишет ли журнал об отклонённых учётных данных этого запроса. Путь запроса не освобождает от записи:
     * его задаёт клиент, и по префиксу служебных вызовов подбор токена остался бы без следа. Сами
     * действия служебных вызовов (удачные) журнал не ведёт — это решено владельцем продукта.
     */
    private boolean journalsRejection(HttpServletRequest request) {
        return isEnabled();
    }

    AuthEventCoalescer coalescer() {
        return coalescer;
    }

    /** Не записанные повторы — в очередь писателя (тесты и остановка экземпляра). */
    void flush() {
        if (coalescer != null) {
            coalescer.flush();
        }
    }

    /**
     * Контекст запроса с настоящим кодом ответа — для события, которое пишет не этот журнал, а другая
     * точка захвата после обработки запроса (вход по токену внешнего провайдера). null — журнал в этом
     * контексте не ведётся.
     */
    public ActivityRequestContext contextOf(HttpServletRequest request, int status) {
        return isEnabled() ? contextAdapter.of(request, status) : null;
    }

    // ---------- API-ключ ----------

    /**
     * Носитель в схеме Bearer — значение вида ключа API (с приставкой ключа). Сессией оно быть не может —
     * строка сессии это UUID, — поэтому его событие пишет фильтр ключей, а фильтр сессий его пропускает.
     * Оба узнают такое значение по форме, а не по признаку в запросе: порядок двух фильтров в цепочке зависит
     * от того, включён ли вход по токену внешнего провайдера, и без него фильтр сессий идёт первым.
     *
     * @param bearer значение после схемы {@code Bearer}, без пробелов по краям
     */
    public static boolean isApiKeyInBearerScheme(String bearer) {
        return bearer != null && bearer.startsWith(ApiKeyAuthentication.TOKEN_PREFIX);
    }

    /**
     * Ключ проверяется на каждом запросе — журнал не должен превращаться в лог опросов CI. Окно — на
     * ключ, адрес клиента, агента и форму маршрута: у второго адреса, работающего с тем же ключом
     * в ту же минуту, будет своя строка входа.
     */
    @Override
    public void apiKeyAuthenticated(HttpServletRequest request, int status, ApiKey key) {
        if (!isEnabled()) {
            return;
        }
        try {
            String path = path(request);
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("path", path);
            // форма маршрута — метод и путь без идентификаторов: чтение и изменение одного ресурса — разные операции
            String route = request.getMethod() + ' ' + CredentialFingerprint.routeShape(path);
            offer("api-key-used|" + key.id() + '|' + context.ip() + '|' + CredentialFingerprint.agent(context.userAgent())
                    + '|' + route,
                    UserActivityRecord.builder()
                            .type(UserActivityType.API_KEY_USED)
                            .action(AuthActivity.API_KEY_AUTHENTICATED)
                            .userId(key.createdBy())
                            .entityType("api_key")
                            .entityId(key.id().toString())
                            .entityTitle(key.name())
                            .onBehalfOf("api_key:" + key.name())
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            // Журнал не должен мешать аутентификации по ключу
            logFailure(auditFailure);
        }
    }

    /**
     * Неудачная аутентификация по предъявленному ключу — того же ряда, что неудачный вход по паролю: подбор
     * и повторное использование отозванного ключа не должны проходить бесследно. Повторы сливаются по окну
     * (известный ключ — по идентификатору, неизвестный — по отпечатку предъявленной строки) и по адресу.
     * Код ответа — настоящий: на открытом маршруте отказавший ключ не меняет ответ (200), и это видно.
     */
    @Override
    public void apiKeyRejected(HttpServletRequest request, int status, String presented, ApiKey key,
                               String rejection) {
        if (!isEnabled()) {
            return;
        }
        try {
            ApiKeyAuthentication.Rejection reason = rejectionOf(rejection);
            boolean malformed = reason == ApiKeyAuthentication.Rejection.MALFORMED;
            // отпечаток, а не сама строка: предъявленное значение в памяти фильтра не хранится
            // отпечаток предъявленной строки стоит и у известного ключа: удалённый ключ следующая попытка
            // найдёт среди неизвестных — и узнается по отпечатку
            String fingerprint = CredentialFingerprint.key(presented);
            String errorCode = errorCodeOf(key, reason);
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("path", path(request));
            details.put("reason", errorCode);
            details.put("key_fingerprint", fingerprint);
            details.put("presented_format", malformed ? "malformed" : "well_formed");
            if (status < 400) {
                // маршрут открыт без входа: клиент получил свой ответ, а не 401
                details.put("public_route", true);
            }
            offer("api-key-rejected|" + (key != null ? key.id() : fingerprint) + '|' + context.ip(),
                    UserActivityRecord.builder()
                            .type(UserActivityType.API_KEY_USED)
                            .action(AuthActivity.API_KEY_AUTHENTICATION_FAILED)
                            .userId(key == null ? UserActivityRecord.ANONYMOUS : key.createdBy())
                            .entityType("api_key")
                            .entityId(key == null ? null : key.id().toString())
                            .entityTitle(key == null ? null : key.name())
                            .result(ActivityResult.FAILURE)
                            .errorCode(errorCode)
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    /** Ключ в схеме Bearer фильтр ключей не проверяет и сессией он не является: отказ тот же — неудачная аутентификация ключом. */
    @Override
    public void apiKeyInBearerScheme(HttpServletRequest request, int status, String presented) {
        if (!journalsRejection(request)) {
            return;
        }
        try {
            String fingerprint = CredentialFingerprint.key(presented);
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("path", path(request));
            details.put("reason", WRONG_SCHEME);
            details.put("key_fingerprint", fingerprint);
            details.put("presented_format", wellFormed(presented) ? "well_formed" : "malformed");
            if (status < 400) {
                details.put("public_route", true);
            }
            // фильтр сессий это значение за токен не считает — по его форме (см. isApiKeyInBearerScheme)
            offer("api-key-wrong-scheme|" + fingerprint + '|' + context.ip(),
                    UserActivityRecord.builder()
                            .type(UserActivityType.API_KEY_USED)
                            .action(AuthActivity.API_KEY_AUTHENTICATION_FAILED)
                            .userId(UserActivityRecord.ANONYMOUS)
                            .displayName(UserActivityRecord.ANONYMOUS)
                            .entityType("api_key")
                            .result(ActivityResult.FAILURE)
                            .errorCode("invalid_api_key")
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    // ---------- токен внешнего провайдера ----------

    /** Токен подписан неверно, просрочен или не того издателя: событие входа с кодом причины и отпечатком токена. */
    @Override
    public void providerTokenRejected(HttpServletRequest request, int status, String token, RuntimeException decoderFailure) {
        JwtRejection rejection = decoderFailure instanceof JwtException jwt ? JwtRejections.of(jwt) : JwtRejection.LOGIN_DISABLED;
        if (!journalsRejection(request)) {
            return;
        }
        try {
            String fingerprint = CredentialFingerprint.token(token);
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>(JwtRejection.claimPresence(token));
            details.put("reason", rejection.code());
            details.put("token_fingerprint", fingerprint);
            offer("provider-token-rejected|" + fingerprint + '|' + context.ip(),
                    UserActivityRecord.builder()
                            .type(UserActivityType.LOGIN_FAILED)
                            .action(AuthActivity.LOGIN)
                            .userId(UserActivityRecord.ANONYMOUS)
                            .displayName(UserActivityRecord.ANONYMOUS)
                            .authMethod(AuthenticationTrace.OIDC)
                            .result(ActivityResult.DENIED)
                            .errorCode(rejection.code())
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    // ---------- токен сессии ----------

    /** Предъявлен токен, под которым сессия не выдавалась или уже закончена и удалена: слить по адресу — токены может быть много. */
    @Override
    public void sessionTokenRejected(HttpServletRequest request, int status, String token) {
        if (!journalsRejection(request)) {
            return;
        }
        try {
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", ERROR_UNKNOWN_SESSION);
            details.put("token_fingerprint", CredentialFingerprint.token(token));
            offer("session-token-rejected|" + context.ip(),
                    UserActivityRecord.builder()
                            .type(UserActivityType.LOGIN_FAILED)
                            .action(AuthActivity.SESSION_REJECTED)
                            .userId(UserActivityRecord.ANONYMOUS)
                            .displayName(UserActivityRecord.ANONYMOUS)
                            .authMethod(AuthenticationTrace.SESSION)
                            .result(ActivityResult.DENIED)
                            .errorCode(ERROR_UNKNOWN_SESSION)
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    /**
     * Сессия выдана до того, как учётную запись отключили, а строка сессии осталась: токен узнают и
     * называют чей он. Это и есть признак ещё действующей попытки пользоваться отозванным доступом.
     */
    @Override
    public void sessionOfDisabledAccount(HttpServletRequest request, int status, String username,
                                          String displayName, UUID sessionId) {
        if (!journalsRejection(request)) {
            return;
        }
        try {
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", ERROR_ACCOUNT_DISABLED);
            details.put("session_id", String.valueOf(sessionId));
            offer("session-disabled|" + sessionId + '|' + context.ip(),
                    UserActivityRecord.builder()
                            .type(UserActivityType.LOGIN_FAILED)
                            .action(AuthActivity.SESSION_REJECTED)
                            .userId(username)
                            .displayName(displayName)
                            .authMethod(AuthenticationTrace.SESSION)
                            .result(ActivityResult.DENIED)
                            .errorCode(ERROR_ACCOUNT_DISABLED)
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    // ---------- запрос без учётных данных ----------

    /**
     * Запрос без входа: одно анонимное событие на адрес и форму маршрута за окно, с числом повторов.
     * Одно событие на запрос заливало бы журнал опросами интерфейса после выхода, а полное молчание
     * оставляло невидимой и проверку поверхности API без учётных данных.
     */
    @Override
    public void unauthenticated(HttpServletRequest request, int status) {
        // предъявленные учётные данные записаны отказом фильтра аутентификации — второй строки нет
        if (recognizedScheme(request.getHeader("Authorization")) || !journalsRejection(request)) {
            return;
        }
        try {
            String path = path(request);
            ActivityRequestContext context = contextAdapter.of(request, status);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("resource", path);
            String verb = UserActivityRoutes.httpVerb(request.getMethod());
            offer("unauthenticated|" + context.ip() + '|' + verb + ' ' + CredentialFingerprint.routeShape(path),
                    UserActivityRecord.builder()
                            .type(UserActivityType.ACCESS_DENIED)
                            .action("http." + verb)
                            .userId(UserActivityRecord.ANONYMOUS)
                            .displayName(UserActivityRecord.ANONYMOUS)
                            .result(ActivityResult.DENIED)
                            .errorCode(AuthActivity.UNAUTHENTICATED)
                            .details(details)
                            .context(context)
                            .build());
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    // ----------

    private void offer(String key, UserActivityRecord record) {
        if (coalescer == null || !coalescer.isEnabled()) {
            record(record);
        } else {
            coalescer.offer(key, record);
        }
    }

    private void record(UserActivityRecord record) {
        try {
            recorder.record(record);
        } catch (RuntimeException auditFailure) {
            logFailure(auditFailure);
        }
    }

    private static String path(HttpServletRequest request) {
        return String.valueOf(request.getRequestURI());
    }

    private static String errorCodeOf(ApiKey key, ApiKeyAuthentication.Rejection rejection) {
        return switch (rejection) {
            case MALFORMED, UNKNOWN -> "invalid_api_key";
            case INACTIVE -> key != null && key.revoked() ? "api_key_revoked" : "api_key_expired";
            case MISMATCH -> "api_key_mismatch";
        };
    }

    /** Имя причины отказа — константа результата проверки ключа; незнакомое имя читается как «ключ неизвестен». */
    private static ApiKeyAuthentication.Rejection rejectionOf(String name) {
        try {
            return ApiKeyAuthentication.Rejection.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException unknown) {
            return ApiKeyAuthentication.Rejection.UNKNOWN;
        }
    }

    /** По форме это ключ: с приставкой и секретом не короче того, по которому ключ ищется в базе. */
    private static boolean wellFormed(String presented) {
        return presented != null && presented.startsWith(ApiKeyAuthentication.TOKEN_PREFIX)
                && presented.length() - ApiKeyAuthentication.TOKEN_PREFIX.length() >= ApiKeyAuthentication.PREFIX_HEX_LENGTH;
    }

    /** Заголовок в схеме, которую разбирают фильтры аутентификации: её отказ они и записали. */
    private static boolean recognizedScheme(String credentials) {
        return credentials != null && (credentials.startsWith("Bearer ") || credentials.startsWith("ApiKey "));
    }

    private static void logFailure(RuntimeException auditFailure) {
        log.warn("user_activity_auth_record_failed {}", auditFailure.toString());
    }
}

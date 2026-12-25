package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;

import java.util.UUID;

/**
 * Как был аутентифицирован запрос: способ входа и идентификатор сессии. Фильтры аутентификации
 * оставляют след в атрибутах запроса, а журнал действий берёт его в контекст каждого события —
 * по одной записи видно, в рамках какой сессии и каким способом человек действовал.
 * Журнал читает след, но не нужен для того, чтобы его оставить.
 */
public final class AuthenticationTrace {

    /** Вход по логину и паролю: у запроса есть сессия. */
    public static final String SESSION = "session";
    /** Вход через внешнего провайдера (JWT). */
    public static final String OIDC = "oidc";
    /** Запрос по API-ключу. */
    public static final String API_KEY = "api_key";

    static final String METHOD_ATTRIBUTE = AuthenticationTrace.class.getName() + ".method";
    static final String SESSION_ATTRIBUTE = AuthenticationTrace.class.getName() + ".sessionId";

    private AuthenticationTrace() {
    }

    public static void mark(HttpServletRequest request, String method, UUID sessionId) {
        request.setAttribute(METHOD_ATTRIBUTE, method);
        if (sessionId != null) {
            request.setAttribute(SESSION_ATTRIBUTE, sessionId.toString());
        }
    }

    public static String method(HttpServletRequest request) {
        return request.getAttribute(METHOD_ATTRIBUTE) instanceof String method ? method : null;
    }

    public static String sessionId(HttpServletRequest request) {
        return request.getAttribute(SESSION_ATTRIBUTE) instanceof String sessionId ? sessionId : null;
    }
}

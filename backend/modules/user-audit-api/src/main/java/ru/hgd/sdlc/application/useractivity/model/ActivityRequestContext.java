package ru.hgd.sdlc.application.useractivity.model;

/**
 * Контекст HTTP-запроса, в рамках которого произошло действие.
 * IP записывается полностью — без обрезки октетов и без хеширования.
 */
public record ActivityRequestContext(
        String ip,
        String userAgent,
        String httpMethod,
        String httpPath,
        String requestId,
        Integer statusCode,
        /** Идентификатор сессии входа; у запроса по API-ключу — идентификатор ключа; null — вход по внешнему провайдеру. */
        String sessionId,
        /** Способ входа: session (логин с паролем), oidc, api_key. */
        String authMethod,
        /**
         * Идентификатор, который прислал доверенный обратный прокси ({@code X-Request-Id}); идентификатором
         * запроса он не становится — тот сервер генерирует сам. null — прокси не доверенный или заголовка нет.
         */
        String upstreamRequestId
) {
    public ActivityRequestContext(String ip, String userAgent, String httpMethod, String httpPath,
                                  String requestId, Integer statusCode) {
        this(ip, userAgent, httpMethod, httpPath, requestId, statusCode, null, null, null);
    }

    public ActivityRequestContext(String ip, String userAgent, String httpMethod, String httpPath,
                                  String requestId, Integer statusCode, String sessionId, String authMethod) {
        this(ip, userAgent, httpMethod, httpPath, requestId, statusCode, sessionId, authMethod, null);
    }
}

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
        String authMethod
) {
    public ActivityRequestContext(String ip, String userAgent, String httpMethod, String httpPath,
                                  String requestId, Integer statusCode) {
        this(ip, userAgent, httpMethod, httpPath, requestId, statusCode, null, null);
    }
}

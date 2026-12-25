package ru.hgd.sdlc.adapters.http.auth;

import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;

/** Разбор схем заголовка Authorization, общий для фильтров аутентификации. */
final class AuthSchemes {

    private AuthSchemes() {
    }

    /**
     * Носитель в схеме Bearer — значение вида ключа API (с приставкой ключа). Сессией оно быть не может —
     * строка сессии это UUID, — поэтому его событие пишет фильтр ключей, а фильтр сессий его пропускает.
     *
     * @param bearer значение после схемы {@code Bearer}, без пробелов по краям
     */
    static boolean isApiKeyInBearerScheme(String bearer) {
        return bearer != null && bearer.startsWith(ApiKeyAuthentication.TOKEN_PREFIX);
    }
}

package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * События входа через внешнего провайдера, которые знает только фильтр токенов security-цепочки:
 * первый ли это запрос с токеном и кто вошёл. Контракт между классами журнала: цепочка сообщает
 * о них через общий порт, а журнал передаёт их сюда.
 */
public interface ProviderLoginJournal {

    /**
     * Первым ли запросом пришёл токен: пока он действует, один токен — одна строка входа, сколько бы
     * запросов с ним ни пришло. Проверяется и запоминается до обработки запроса: параллельные запросы
     * интерфейса после входа не оставляют вторую строку.
     */
    boolean firstRequest(Jwt jwt);

    /**
     * Событие входа — после обработки запроса, с настоящим кодом ответа: первый запрос с токеном
     * мог получить и 403, и 404, а не только 200.
     *
     * @param user вошедший — пользователь домена identity; тип не назван, чтобы ядро не зависело от identity
     */
    void loggedIn(Object user, Jwt jwt, HttpServletRequest request, int status);
}

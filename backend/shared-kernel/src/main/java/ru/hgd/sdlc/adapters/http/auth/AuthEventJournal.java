package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;

import java.util.UUID;

/**
 * События аутентификации, которые видит security-цепочка: запросы по API-ключу, принятые и отвергнутые
 * учётные данные, запрос без входа.
 * Порт объявлен здесь, а реализует его только журнал действий; в роли без журнала бина нет,
 * и фильтры собираются с null — ответ клиенту от этого не зависит.
 * Событие уходит после обработки запроса, поэтому код ответа передаётся настоящий.
 * Предъявленное значение (ключ, токен) реализация заменяет отпечатком — в память журнала оно не попадает.
 */
public interface AuthEventJournal {

    /** Ключ API, которым аутентифицирован запрос. */
    record ApiKey(UUID id, String name, String createdBy, boolean revoked) {
    }

    /** Ведётся ли журнал в этом контексте; false — события не записываются. */
    boolean isEnabled();

    /** Запрос аутентифицирован действующим ключом API. */
    void apiKeyAuthenticated(HttpServletRequest request, int status, ApiKey key);

    /**
     * Предъявлен ключ, который не аутентифицировал запрос; {@code key} — null, если ключ неизвестен.
     *
     * @param rejection имя причины отказа — константы результата проверки ключа; ядро не знает этого перечисления
     */
    void apiKeyRejected(HttpServletRequest request, int status, String presented, ApiKey key, String rejection);

    /** Значение вида ключа API предъявлено в схеме Bearer, которую фильтр ключей не разбирает. */
    void apiKeyInBearerScheme(HttpServletRequest request, int status, String presented);

    /**
     * Токен внешнего провайдера не принят декодером либо проверять его некому: {@code decoderFailure} —
     * исключение декодера как есть, null — вход по токену провайдера в этом экземпляре выключен. Причину
     * отказа для события выбирает журнал: декодер собирает текст из знаков самого токена, и этот текст
     * остаётся здесь.
     */
    void providerTokenRejected(HttpServletRequest request, int status, String token, RuntimeException decoderFailure);

    /** Предъявлен токен сессии, под которым сессия не выдавалась или уже удалена. */
    void sessionTokenRejected(HttpServletRequest request, int status, String token);

    /** Предъявлен токен сессии отключённой учётной записи. */
    void sessionOfDisabledAccount(HttpServletRequest request, int status, String username,
                                  String displayName, UUID sessionId);

    /** Запрос без учётных данных в схеме, которую разбирают фильтры аутентификации. */
    void unauthenticated(HttpServletRequest request, int status);
}

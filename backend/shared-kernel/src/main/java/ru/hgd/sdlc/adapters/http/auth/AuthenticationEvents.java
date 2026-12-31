package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Map;
import java.util.UUID;

/**
 * Что цепочка безопасности видит при установлении личности запроса. Общие фильтры только сообщают
 * об этом и не знают, кто слушает: журнал действий реализует порт в сборках Control Plane и Standalone,
 * а в роли без журнала (worker) слушателя нет — фильтры собираются с null и работают молча, ответ
 * клиенту от этого не зависит. Событие уходит после обработки запроса, поэтому код ответа передаётся
 * настоящий. Предъявленное значение (ключ, токен) слушатель заменяет отпечатком.
 */
public interface AuthenticationEvents {

    /** Вход по логину и паролю: у запроса есть сессия. */
    String SESSION = "session";
    /** Вход через внешнего провайдера (JWT). */
    String OIDC = "oidc";
    /** Запрос по API-ключу. */
    String API_KEY = "api_key";

    /** Ключ API, которым аутентифицирован запрос. */
    record ApiKey(UUID id, String name, String createdBy, boolean revoked, String keyType,
                  UUID actorUserId, String actorLogin) {
        public String userId() {
            return "SYSTEM".equals(keyType) ? "system" : actorLogin;
        }

        public String onBehalfOf() {
            return "api_key:" + name;
        }

        public void addFacts(Map<String, Object> details) {
            details.put("key_id", id.toString());
            details.put("key_type", keyType);
            details.put("issued_by", createdBy);
            if (actorUserId != null) {
                details.put("actor_user_id", actorUserId.toString());
            }
        }
    }

    /**
     * Цепочка узнала способ входа запроса по предъявленным учётным данным — даже если они потом
     * не прошли; {@code sessionId} — сессия либо сам идентификатор ключа, null, если его нет.
     */
    void recognized(HttpServletRequest request, String method, UUID sessionId);

    /** Запрос аутентифицирован действующим ключом API. */
    void apiKeyAuthenticated(HttpServletRequest request, int status, ApiKey key);

    /**
     * Предъявлен ключ, который не аутентифицировал запрос; {@code key} — null, если ключ неизвестен.
     *
     * @param rejection имя причины отказа — константы результата проверки ключа; цепочка не знает этого перечисления
     */
    void apiKeyRejected(HttpServletRequest request, int status, String presented, ApiKey key, String rejection);

    /** Значение вида ключа API предъявлено в схеме Bearer, которую фильтр ключей не разбирает. */
    void apiKeyInBearerScheme(HttpServletRequest request, int status, String presented);

    /**
     * Токен внешнего провайдера не принят декодером либо проверять его некому: {@code decoderFailure} —
     * исключение декодера как есть, null — вход по токену провайдера в этом экземпляре выключен. Причину
     * отказа для события выбирает слушающий: декодер собирает текст из знаков самого токена.
     */
    void providerTokenRejected(HttpServletRequest request, int status, String token, RuntimeException decoderFailure);

    /**
     * Первым ли запросом пришёл токен: слушающий проверяет и запоминает это до обработки запроса.
     */
    boolean firstRequest(Jwt jwt);

    /**
     * Запрос с токеном внешнего провайдера обработан — с настоящим кодом ответа.
     *
     * @param user вошедший — пользователь домена identity; тип не назван, чтобы цепочка не зависела от identity
     */
    void loggedIn(Object user, Jwt jwt, HttpServletRequest request, int status);

    /** Предъявлен токен сессии, под которым сессия не выдавалась или уже удалена. */
    void sessionTokenRejected(HttpServletRequest request, int status, String token);

    /** Предъявлен токен сессии отключённой учётной записи. */
    void sessionOfDisabledAccount(HttpServletRequest request, int status, String username,
                                  String displayName, UUID sessionId);

    /** Запрос без учётных данных в схеме, которую разбирают фильтры аутентификации. */
    void unauthenticated(HttpServletRequest request, int status);

    /**
     * Отказ в доступе тому, кто вошёл, на уровне цепочки: роль не подошла под адрес.
     *
     * @param reason      текст отказа, который получил клиент; может быть пуст или null
     * @param requiredRole роль, которой не хватило, или пояснение, почему она не названа; может быть null
     */
    void accessDenied(HttpServletRequest request, int status, String reason, String requiredRole);
}

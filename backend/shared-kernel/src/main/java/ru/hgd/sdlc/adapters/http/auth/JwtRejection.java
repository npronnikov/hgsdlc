package ru.hgd.sdlc.adapters.http.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Почему декодер не принял токен внешнего провайдера — стабильный код и текст отказа для журнала.
 * Декодер сообщает причину текстом, собранным из знаков самого токена (заголовка и полезной нагрузки,
 * которые не проверены): в журнал этот текст не идёт — событие называет код и постоянное пояснение,
 * а подделать строку журнала через токен нельзя.
 */
public record JwtRejection(String code, String message) {

    public static final String TOKEN_EXPIRED = "token_expired";
    public static final String INVALID_SIGNATURE = "invalid_signature";
    public static final String ISSUER_MISMATCH = "issuer_mismatch";
    public static final String AUDIENCE_MISMATCH = "audience_mismatch";
    public static final String LIFETIME_EXCEEDED = "lifetime_exceeded";
    public static final String MALFORMED_TOKEN = "malformed_token";
    /** Причину по тексту декодера узнать не удалось — отказ всё равно записывается. */
    public static final String INVALID_TOKEN = "invalid_token";
    /** Вход по токену внешнего провайдера в этом экземпляре выключен: декодера нет, проверять носитель некому. */
    public static final JwtRejection LOGIN_DISABLED =
            new JwtRejection("provider_login_disabled", "Provider login is not enabled");

    /** Верхняя граница длины носителя, полезную нагрузку которого разбирают: то же значение, что и в журнале действий. */
    private static final int MAX_TOKEN_LENGTH = 16_000;

    /** Разбор полезной нагрузки токена без проверки подписи: только факты наличия имён. */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Причина по тексту декодера; null — текст причины не узнается. */
    public static JwtRejection byDescription(String description) {
        if (description == null) {
            return null;
        }
        String text = description.toLowerCase(Locale.ROOT);
        if (text.contains("expired at") || text.contains("used before") || text.contains("not yet valid")) {
            return new JwtRejection(TOKEN_EXPIRED, "Provider token rejected: expired or not yet valid");
        }
        if (text.contains("iss claim") || text.contains("issuer")) {
            return new JwtRejection(ISSUER_MISMATCH, "Provider token rejected: issuer");
        }
        if (text.contains("aud claim") || text.contains("audience")) {
            return new JwtRejection(AUDIENCE_MISMATCH, "Provider token rejected: audience");
        }
        if (text.contains("lifetime exceeds")) {
            return new JwtRejection(LIFETIME_EXCEEDED, "Provider token rejected: lifetime exceeds the allowed maximum");
        }
        if (text.contains("signed jwt rejected") || text.contains("signature") || text.contains("no matching key")
                || text.contains("algorithm") || text.contains("jws header")) {
            return new JwtRejection(INVALID_SIGNATURE, "Provider token rejected: signature or signing key");
        }
        if (text.contains("malformed") || text.contains("serialization") || text.contains("dot delimiter")
                || text.contains("parsing") || text.contains("not a json") || text.contains("json object")) {
            return new JwtRejection(MALFORMED_TOKEN, "Provider token rejected: malformed token");
        }
        return null;
    }

    /**
     * Факты об отклонённом токене, которые читаются без проверки подписи: есть ли в нём издатель и
     * субъект. Только presence — не значения: полезная нагрузка не проверена и могла быть подделана.
     * Разобрать не удалось — фактов нет.
     */
    public static Map<String, Object> claimPresence(String token) {
        Map<String, Object> facts = new LinkedHashMap<>();
        if (token == null || token.length() > MAX_TOKEN_LENGTH) {
            return facts;
        }
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length < 2 || parts[1].isEmpty()) {
                return facts;
            }
            JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
            if (claims.isObject()) {
                facts.put("has_issuer", claims.hasNonNull("iss"));
                facts.put("has_subject", claims.hasNonNull("sub"));
            }
        } catch (Exception unreadable) {
            return new LinkedHashMap<>();
        }
        return facts;
    }
}

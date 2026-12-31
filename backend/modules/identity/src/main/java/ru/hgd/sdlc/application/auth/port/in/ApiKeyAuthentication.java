package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

/**
 * Итог проверки предъявленного ключа API: либо действующий ключ, либо причина отказа.
 */
public record ApiKeyAuthentication(ApiKeyEntity key, Rejection rejection, String actorLogin) {

    /** Приставка, с которой начинается каждый выданный ключ. */
    public static final String TOKEN_PREFIX = "hgd_";

    /** Длина части секрета, по которой ключ ищется в базе. */
    public static final int PREFIX_HEX_LENGTH = 8;

    /** Почему предъявленный ключ не принят. */
    public enum Rejection {
        /** Не формат ключа: без префикса или с префиксом короче нужного. */
        MALFORMED,
        /** Префикса нет среди сохранённых ключей. */
        UNKNOWN,
        /** Ключ отозван или истёк — сам ключ известен. */
        INACTIVE,
        /** Префикс совпал с сохранённым ключом, а секрет — нет. */
        MISMATCH
    }

    public static ApiKeyAuthentication authenticated(ApiKeyEntity key) {
        return authenticated(key, null);
    }

    public static ApiKeyAuthentication authenticated(ApiKeyEntity key, String actorLogin) {
        return new ApiKeyAuthentication(java.util.Objects.requireNonNull(key, "key"), null, actorLogin);
    }

    public static ApiKeyAuthentication rejected(Rejection rejection) {
        return new ApiKeyAuthentication(null, rejection, null);
    }

    public static ApiKeyAuthentication rejected(Rejection rejection, ApiKeyEntity key) {
        return new ApiKeyAuthentication(key, rejection, null);
    }

    /** Ключ приложен к отказу тоже (чтобы назвать отозванный ключ) — успех определяется только причиной. */
    public boolean authenticated() {
        return rejection == null && key != null;
    }
}

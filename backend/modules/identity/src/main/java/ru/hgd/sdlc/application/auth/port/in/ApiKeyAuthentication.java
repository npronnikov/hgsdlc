package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

/**
 * Итог проверки предъявленного ключа API: либо действующий ключ, либо причина отказа.
 */
public record ApiKeyAuthentication(ApiKeyEntity key, Rejection rejection) {

    /** Приставка, с которой начинается каждый выданный ключ. */
    public static final String TOKEN_PREFIX = "hgd_";

    /**
     * По форме это ключ: с приставкой и секретом не короче того, по которому ключ ищется в базе.
     * Так отличают опечатку от попытки со значением, похожим на ключ.
     */
    public static boolean wellFormed(String presented) {
        if (presented == null || !presented.startsWith(TOKEN_PREFIX)) {
            return false;
        }
        return presented.length() - TOKEN_PREFIX.length() >= PREFIX_HEX_LENGTH;
    }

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
        return new ApiKeyAuthentication(java.util.Objects.requireNonNull(key, "key"), null);
    }

    public static ApiKeyAuthentication rejected(Rejection rejection) {
        return new ApiKeyAuthentication(null, rejection);
    }

    public static ApiKeyAuthentication rejected(Rejection rejection, ApiKeyEntity key) {
        return new ApiKeyAuthentication(key, rejection);
    }

    /** Ключ приложен к отказу тоже (чтобы назвать отозванный ключ) — успех определяется только причиной. */
    public boolean authenticated() {
        return rejection == null && key != null;
    }
}

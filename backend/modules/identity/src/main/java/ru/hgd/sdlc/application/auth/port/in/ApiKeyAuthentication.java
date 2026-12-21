package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

/**
 * Итог проверки предъявленного ключа API: либо действующий ключ, либо причина отказа. Причина нужна журналу
 * действий: неудачная аутентификация по ключу записывается так же, как неудачный вход по паролю.
 */
public record ApiKeyAuthentication(ApiKeyEntity key, Rejection rejection) {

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

    /** Ключ приложен к отказу тоже (чтобы журнал назвал отозванный ключ) — успех определяется только причиной. */
    public boolean authenticated() {
        return rejection == null && key != null;
    }
}

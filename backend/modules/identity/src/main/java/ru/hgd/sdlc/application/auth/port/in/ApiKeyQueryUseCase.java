package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.util.List;
import java.util.Optional;

public interface ApiKeyQueryUseCase {
    List<ApiKeyEntity> listApiKeys();
    Optional<ApiKeyEntity> authenticateApiKey(String rawToken);

    /**
     * То же, что {@link #authenticateApiKey}, но отказ называет его причину. Роли без журнала действий
     * достаточно общего отказа: причину различает реализация, у которой есть повод её узнать.
     */
    default ApiKeyAuthentication checkApiKey(String rawToken) {
        return authenticateApiKey(rawToken).map(ApiKeyAuthentication::authenticated)
                .orElse(ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.UNKNOWN));
    }
}

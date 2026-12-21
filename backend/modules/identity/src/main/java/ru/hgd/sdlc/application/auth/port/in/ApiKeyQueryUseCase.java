package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.util.List;
import java.util.Optional;

public interface ApiKeyQueryUseCase {
    List<ApiKeyEntity> listApiKeys();
    Optional<ApiKeyEntity> authenticateApiKey(String rawToken);

    /** То же, что {@link #authenticateApiKey}, но отказ называет его причину — её записывает журнал действий. */
    ApiKeyAuthentication checkApiKey(String rawToken);
}

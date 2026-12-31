package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public interface ApiKeyCommandUseCase {
    record CreateApiKeyResult(ApiKeyEntity key, String plaintext) {}

    CreateApiKeyResult createApiKey(String name, Instant expiresAt, Set<String> allowedProjectIds,
                                   String createdBy, ApiKeyActor actor);

    ApiKeyEntity revokeApiKey(UUID id);

    /** Заменяет список проектов, к которым привязан ключ (живой ключ, не отозванный). */
    ApiKeyEntity updateApiKeyProjects(UUID id, Set<String> allowedProjectIds);
}

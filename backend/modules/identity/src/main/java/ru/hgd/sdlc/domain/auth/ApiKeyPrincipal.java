package ru.hgd.sdlc.domain.auth;

import java.util.Set;
import java.util.UUID;

/** Актёр запроса по API-ключу: сам ключ, а не учётная запись его владельца. */
public record ApiKeyPrincipal(ApiKeyEntity apiKey, String actorLogin) {
    public ApiKeyPrincipal(ApiKeyEntity apiKey) {
        this(apiKey, null);
    }

    public ApiKeyActor.Type keyType() { return apiKey.getKeyType(); }
    public UUID actorUserId() { return apiKey.getActorUserId(); }
    public String createdBy() { return apiKey.getCreatedBy(); }

    public Set<String> allowedProjectIds() {
        return apiKey.getAllowedProjectIds();
    }
}

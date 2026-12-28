package ru.hgd.sdlc.domain.auth;

import java.util.Set;

/** Актёр запроса по API-ключу: сам ключ, а не учётная запись его владельца. */
public record ApiKeyPrincipal(ApiKeyEntity apiKey) {
    public Set<String> allowedProjectIds() {
        return apiKey.getAllowedProjectIds();
    }
}

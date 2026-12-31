package ru.hgd.sdlc.adapters.rest.external;

import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

public record ExternalActor(UUID keyId, String keyName, ApiKeyActor.Type keyType, Set<String> projectIds,
                            String createdBy, User user) {
    public boolean system() {
        return keyType == ApiKeyActor.Type.SYSTEM;
    }

    public User requireUser() {
        if (user == null) {
            throw new ForbiddenException("User API key required");
        }
        return user;
    }

    public boolean includes(UUID projectId) {
        return projectId != null && projectIds.contains(projectId.toString());
    }
}

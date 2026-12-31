package ru.hgd.sdlc.domain.auth;

import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

public record ApiKeyActor(Type keyType, UUID actorUserId) {
    public enum Type { SYSTEM, USER }

    public ApiKeyActor {
        if (keyType == null || (keyType == Type.USER) != (actorUserId != null)) {
            throw new ValidationException("USER requires actor_user_id and SYSTEM forbids it");
        }
    }

    public static ApiKeyActor system() {
        return new ApiKeyActor(Type.SYSTEM, null);
    }
}

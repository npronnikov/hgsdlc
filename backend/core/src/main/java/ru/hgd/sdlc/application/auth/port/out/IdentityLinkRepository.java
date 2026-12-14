package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;

import java.util.Optional;
import java.util.UUID;

public interface IdentityLinkRepository {
    /** Линк пользователя к конкретному IdP (UNIQUE(user_id, issuer)). */
    Optional<IdentityLinkEntity> findByUserIdAndIssuer(UUID userId, String issuer);

    IdentityLinkEntity save(IdentityLinkEntity link);
}

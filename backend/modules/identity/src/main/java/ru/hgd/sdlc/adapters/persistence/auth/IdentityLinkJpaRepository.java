package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;

import java.util.Optional;
import java.util.UUID;

public interface IdentityLinkJpaRepository extends JpaRepository<IdentityLinkEntity, UUID> {
    Optional<IdentityLinkEntity> findByUserIdAndIssuer(UUID userId, String issuer);
}

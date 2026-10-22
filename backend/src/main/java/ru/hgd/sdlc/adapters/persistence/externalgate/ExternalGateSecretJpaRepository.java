package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateSecretEntity;

import java.util.UUID;

public interface ExternalGateSecretJpaRepository extends JpaRepository<ExternalGateSecretEntity, UUID> {
}

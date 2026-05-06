package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PublicationRequestJpaRepository extends JpaRepository<PublicationRequest, UUID> {
    Optional<PublicationRequest> findByEntityTypeAndEntityIdAndVersion(PublicationEntityType entityType, String entityId, String version);

    List<PublicationRequest> findByStatusOrderByCreatedAtDesc(PublicationStatus status);

    List<PublicationRequest> findAllByOrderByCreatedAtDesc();
}

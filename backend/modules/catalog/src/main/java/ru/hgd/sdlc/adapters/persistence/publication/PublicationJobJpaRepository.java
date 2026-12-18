package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;

import java.util.List;
import java.util.UUID;

public interface PublicationJobJpaRepository extends JpaRepository<PublicationJobPersistenceEntity, UUID> {
    List<PublicationJobPersistenceEntity> findByStatusOrderByCreatedAtDesc(PublicationJobStatus status);

    List<PublicationJobPersistenceEntity> findAllByOrderByCreatedAtDesc();

    List<PublicationJobPersistenceEntity> findByRequestIdOrderByCreatedAtDesc(UUID requestId);
}

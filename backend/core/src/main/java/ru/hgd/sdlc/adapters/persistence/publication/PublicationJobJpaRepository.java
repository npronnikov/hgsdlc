package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;

import java.util.List;
import java.util.UUID;

public interface PublicationJobJpaRepository extends JpaRepository<PublicationJob, UUID> {
    List<PublicationJob> findByStatusOrderByCreatedAtDesc(PublicationJobStatus status);

    List<PublicationJob> findAllByOrderByCreatedAtDesc();

    List<PublicationJob> findByRequestIdOrderByCreatedAtDesc(UUID requestId);
}

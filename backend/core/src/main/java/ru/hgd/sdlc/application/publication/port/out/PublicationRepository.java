package ru.hgd.sdlc.application.publication.port.out;

import ru.hgd.sdlc.domain.publication.*;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PublicationRepository {
    Optional<PublicationRequest> findRequestByEntityTypeAndEntityIdAndVersion(
            PublicationEntityType entityType,
            String entityId,
            String version
    );

    Optional<PublicationRequest> lockRequest(PublicationEntityType entityType, String entityId, String version);

    List<PublicationRequest> findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus status);

    List<PublicationRequest> findAllRequestsByOrderByCreatedAtDesc();

    int claimForApproval(UUID id, Instant now);

    int transitionIfCurrent(UUID id, Instant now, Collection<PublicationStatus> current, PublicationStatus target);

    PublicationRequest saveRequest(PublicationRequest publicationRequest);

    PublicationApproval saveApproval(PublicationApproval publicationApproval);

    List<PublicationApproval> findApprovalsByRequestIdOrderByCreatedAtDesc(UUID requestId);

    List<PublicationJob> findJobsByStatusOrderByCreatedAtDesc(PublicationJobStatus status);

    List<PublicationJob> findAllJobsByOrderByCreatedAtDesc();

    List<PublicationJob> findJobsByRequestIdOrderByCreatedAtDesc(UUID requestId);

    PublicationJob saveJob(PublicationJob publicationJob);
}

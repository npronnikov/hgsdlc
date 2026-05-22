package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PublicationRequestJpaRepository extends JpaRepository<PublicationRequest, UUID> {
    Optional<PublicationRequest> findByEntityTypeAndEntityIdAndVersion(PublicationEntityType entityType, String entityId, String version);

    List<PublicationRequest> findByStatusOrderByCreatedAtDesc(PublicationStatus status);

    List<PublicationRequest> findAllByOrderByCreatedAtDesc();

    // Atomic PENDING_APPROVAL → APPROVED claim; only the winner of a concurrent approve race updates a row.
    @Modifying
    @Query("update PublicationRequest r " +
            "set r.status = :approved, r.approvalCount = r.approvalCount + 1, r.updatedAt = :now, r.lastError = null " +
            "where r.id = :id and r.status = :pending")
    int claimForApproval(@Param("id") UUID id,
                         @Param("now") Instant now,
                         @Param("pending") PublicationStatus pending,
                         @Param("approved") PublicationStatus approved);

    // Atomic status transition gated on the current DB status; defeats stale-entity overwrites under concurrency.
    @Modifying
    @Query("update PublicationRequest r " +
            "set r.status = :target, r.updatedAt = :now, r.lastError = null " +
            "where r.id = :id and r.status in :current")
    int transitionIfCurrent(@Param("id") UUID id,
                            @Param("now") Instant now,
                            @Param("current") Collection<PublicationStatus> current,
                            @Param("target") PublicationStatus target);
}

package ru.hgd.sdlc.adapters.persistence.publication;

import ru.hgd.sdlc.domain.publication.*;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "PublicationRequest")
@Table(name = "publication_requests")
public class PublicationRequestPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "entity_type", nullable = false, length = 32)
    private PublicationEntityType entityType;

    @Column(name = "entity_id", nullable = false, length = 255)
    private String entityId;

    @Column(nullable = false, length = 64)
    private String version;

    @Column(name = "canonical_name", nullable = false, length = 255)
    private String canonicalName;

    @Column(nullable = false, length = 128)
    private String author;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PublicationStatus status;

    @Column(name = "approval_count", nullable = false)
    private int approvalCount;

    @Column(name = "required_approvals", nullable = false)
    private int requiredApprovals;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    public static PublicationRequestPersistenceEntity fromDomain(PublicationRequest value) {
        return PublicationRequestPersistenceEntity.builder()
                .id(value.getId())
                .entityType(value.getEntityType())
                .entityId(value.getEntityId())
                .version(value.getVersion())
                .canonicalName(value.getCanonicalName())
                .author(value.getAuthor())
                .status(value.getStatus())
                .approvalCount(value.getApprovalCount())
                .requiredApprovals(value.getRequiredApprovals())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .lastError(value.getLastError())
                .build();
    }

    public PublicationRequest toDomain() {
        return PublicationRequest.builder()
                .id(id)
                .entityType(entityType)
                .entityId(entityId)
                .version(version)
                .canonicalName(canonicalName)
                .author(author)
                .status(status)
                .approvalCount(approvalCount)
                .requiredApprovals(requiredApprovals)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .lastError(lastError)
                .build();
    }
}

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
@Entity(name = "PublicationApproval")
@Table(name = "publication_approvals")
public class PublicationApprovalPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "request_id", nullable = false)
    private UUID requestId;

    @Column(nullable = false, length = 128)
    private String approver;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PublicationDecision decision;

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static PublicationApprovalPersistenceEntity fromDomain(PublicationApproval value) {
        return PublicationApprovalPersistenceEntity.builder()
                .id(value.getId())
                .requestId(value.getRequestId())
                .approver(value.getApprover())
                .decision(value.getDecision())
                .comment(value.getComment())
                .createdAt(value.getCreatedAt())
                .build();
    }

    public PublicationApproval toDomain() {
        return PublicationApproval.builder()
                .id(id)
                .requestId(requestId)
                .approver(approver)
                .decision(decision)
                .comment(comment)
                .createdAt(createdAt)
                .build();
    }
}

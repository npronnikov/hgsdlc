package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.*;
import lombok.*;
import ru.hgd.sdlc.domain.auth.TeamRole;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "gate_review_slots")
public class GateReviewSlotEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "review_cycle_id", nullable = false, updatable = false)
    private UUID reviewCycleId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reviewer_role", nullable = false, updatable = false, length = 64)
    private TeamRole reviewerRole;

    @Column(name = "reviewer_user_id")
    private UUID reviewerUserId;

    @Column(name = "reviewer_username", length = 128)
    private String reviewerUsername;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private GateReviewSlotStatus status;

    @Column(name = "decision_comment", columnDefinition = "TEXT")
    private String decisionComment;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

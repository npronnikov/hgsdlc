package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "gate_review_cycles")
public class GateReviewCycleEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "gate_id", nullable = false, updatable = false)
    private UUID gateId;

    @Enumerated(EnumType.STRING)
    @Column(name = "initial_verdict", nullable = false, updatable = false, length = 16)
    private GateReviewVerdict initialVerdict;

    @Column(name = "initial_decision_payload_json", updatable = false, columnDefinition = "TEXT")
    private String initialDecisionPayloadJson;

    @Column(name = "initiated_by_user_id", nullable = false, updatable = false)
    private UUID initiatedByUserId;

    @Column(name = "initiated_by_username", nullable = false, updatable = false, length = 128)
    private String initiatedByUsername;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private GateReviewCycleStatus status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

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
@Table(name = "gate_instances")
public class GateInstanceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "node_execution_id", nullable = false)
    private UUID nodeExecutionId;

    @Column(name = "node_id", nullable = false, length = 255)
    private String nodeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "gate_kind", nullable = false, length = 64)
    private GateKind gateKind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 64)
    private GateStatus status;

    @Column(name = "assignee_role", length = 64)
    private String assigneeRole;

    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "clarification_turn")
    private Integer clarificationTurn;

    @Column(name = "opened_at", nullable = false)
    private Instant openedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

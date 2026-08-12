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
@Table(name = "audit_events")
public class AuditEventEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "node_execution_id")
    private UUID nodeExecutionId;

    @Column(name = "gate_id")
    private UUID gateId;

    @Column(name = "sequence_no", nullable = false, insertable = false)
    private long sequenceNo;

    @Column(name = "event_type", nullable = false, length = 128)
    private String eventType;

    @Column(name = "event_time", nullable = false)
    private Instant eventTime;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false, length = 32)
    private ActorType actorType;

    @Column(name = "actor_id", length = 128)
    private String actorId;

    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;
}

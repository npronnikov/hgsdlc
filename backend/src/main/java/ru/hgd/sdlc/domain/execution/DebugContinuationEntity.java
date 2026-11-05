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
@Table(name = "debug_continuations")
public class DebugContinuationEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "request_key", nullable = false, length = 128)
    private String requestKey;

    @Column(name = "checkpoint_node_execution_id", nullable = false)
    private UUID checkpointNodeExecutionId;

    @Column(name = "draft_resource_version", nullable = false)
    private long draftResourceVersion;

    @Column(name = "frozen_payload_json", nullable = false, columnDefinition = "TEXT")
    private String frozenPayloadJson;

    @Column(name = "failure_code", length = 64)
    private String failureCode;

    @Column(name = "dispatch_epoch")
    private Long dispatchEpoch;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DebugContinuationStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

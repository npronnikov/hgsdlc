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
@Table(name = "node_executions")
public class NodeExecutionEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "node_id", nullable = false, length = 255)
    private String nodeId;

    @Column(name = "node_kind", nullable = false, length = 64)
    private String nodeKind;

    @Column(name = "attempt_no", nullable = false)
    private int attemptNo;

    @Column(name = "current_line")
    private Boolean currentLine;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NodeExecutionStatus status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "error_code", length = 128)
    private String errorCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "pre_attempt_sha", length = 64)
    private String preAttemptSha;

    @Column(name = "checkpoint_ref", length = 512)
    private String checkpointRef;

    @Column(name = "pre_attempt_created_at")
    private Instant preAttemptCreatedAt;

    @Column(name = "agent_session_id", length = 255)
    private String agentSessionId;

    @Column(name = "effective_model", length = 255)
    private String effectiveModel;

    @Column(name = "requested_model", length = 255)
    private String requestedModel;

    @Column(name = "step_summary_json", columnDefinition = "TEXT")
    private String stepSummaryJson;

    @Column(name = "token_usage_json", columnDefinition = "TEXT")
    private String tokenUsageJson;

    @Column(name = "clarification_state_json", columnDefinition = "TEXT")
    private String clarificationStateJson;

    @Column(name = "clarification_active_millis")
    private Long clarificationActiveMillis;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

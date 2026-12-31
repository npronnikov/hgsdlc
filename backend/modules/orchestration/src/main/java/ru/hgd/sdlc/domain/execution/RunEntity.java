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
@Table(name = "runs")
public class RunEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "target_branch", nullable = false, updatable = false, length = 255)
    private String targetBranch;

    @Column(name = "flow_canonical_name", nullable = false, updatable = false, length = 255)
    private String flowCanonicalName;

    @Column(name = "flow_snapshot_json", nullable = false, columnDefinition = "TEXT")
    private String flowSnapshotJson;

    @Column(name = "catalog_snapshot_json", updatable = false, columnDefinition = "TEXT")
    private String catalogSnapshotJson;

    @Column(name = "debug_flow_baseline_json", columnDefinition = "TEXT")
    private String debugFlowBaselineJson;

    @Column(name = "debug_continuation_epoch", nullable = false)
    @Builder.Default
    private long debugContinuationEpoch = 0;

    @Column(name = "debug_new_session_pending", nullable = false)
    @Builder.Default
    private boolean debugNewSessionPending = false;

    @Column(name = "model_resolution_json", columnDefinition = "TEXT")
    private String modelResolutionJson;

    @Column(name = "checkpoint_mode", length = 32)
    private String checkpointMode;

    @Column(name = "mcp_snapshot_json", columnDefinition = "TEXT")
    private String mcpSnapshotJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "launch_source", nullable = false, length = 32)
    @Builder.Default
    private RunLaunchSource launchSource = RunLaunchSource.RUN_CONSOLE;

    @Convert(converter = AiSessionModeConverter.class)
    @Column(name = "ai_session_mode", nullable = false, length = 64)
    @Builder.Default
    private AiSessionMode aiSessionMode = AiSessionMode.ISOLATED_ATTEMPT_SESSIONS;

    @Column(name = "run_session_id", length = 255)
    private String runSessionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "acp_process_status", length = 32)
    private AcpProcessStatus acpProcessStatus;

    @Column(name = "acp_process_started_at")
    private Instant acpProcessStartedAt;

    @Column(name = "acp_process_last_seen_at")
    private Instant acpProcessLastSeenAt;

    @Column(name = "acp_process_command", columnDefinition = "TEXT")
    private String acpProcessCommand;

    @Column(name = "acp_process_pid")
    private Long acpProcessPid;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_mode", nullable = false, length = 16)
    @Builder.Default
    private RunPublishMode publishMode = RunPublishMode.LOCAL;

    @Column(name = "work_branch", nullable = false, length = 255)
    @Builder.Default
    private String workBranch = "main";

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus publishStatus = RunPublishStatus.PENDING;

    @Column(name = "publish_error_step", length = 64)
    private String publishErrorStep;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private RunStatus status;

    @Column(name = "external_gate_retry_reserved_at")
    private Instant externalGateRetryReservedAt;

    @Column(name = "queued_reason", length = 64)
    private String queuedReason;

    @Column(name = "queued_gate_id")
    private UUID queuedGateId;

    @Column(name = "queued_at")
    private Instant queuedAt;

    @Column(name = "current_node_id", nullable = false, length = 255)
    private String currentNodeId;

    @Column(name = "feature_request", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String featureRequest;

    /** Immutable launch input: parameter retries render from this persisted snapshot. */
    @Column(name = "environment_json", updatable = false, columnDefinition = "TEXT")
    private String environmentJson;

    @Column(name = "launch_params_json", columnDefinition = "TEXT")
    private String launchParamsJson;

    @Column(name = "context_file_manifest_json", columnDefinition = "TEXT")
    private String contextFileManifestJson;

    @Column(name = "workspace_root", length = 2048)
    private String workspaceRoot;

    @Column(name = "schedule_id")
    private UUID scheduleId;

    @Column(name = "scheduled_for")
    private Instant scheduledFor;

    @Column(name = "error_code", length = 128)
    private String errorCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "token_usage_json", columnDefinition = "TEXT")
    private String tokenUsageJson;

    @Column(name = "debug_mode", nullable = false)
    @Builder.Default
    private boolean debugMode = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "gate_mode", nullable = false, length = 32)
    @Builder.Default
    private RunGateMode gateMode = RunGateMode.REQUIRE_ALL_GATES;

    @Column(name = "created_by", nullable = false, updatable = false, length = 128)
    private String createdBy;

    @Column(name = "api_key_id", updatable = false)
    private UUID apiKeyId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "cleared_at")
    private Instant clearedAt;

    @Column(name = "benchmark_protected", nullable = false)
    @Builder.Default
    private boolean benchmarkProtected = false;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    public void markExecutionFailed(String errorCode, String message, Instant finishedAt) {
        this.status = RunStatus.FAILED;
        this.publishStatus = RunPublishStatus.SKIPPED;
        this.errorCode = errorCode;
        this.errorMessage = message;
        this.finishedAt = finishedAt;
    }

    public boolean usesPerAttemptCheckpoints() {
        return "PER_ATTEMPT".equals(checkpointMode);
    }
}

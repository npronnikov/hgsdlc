package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "run_schedules")
public class RunScheduleEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "flow_canonical_name", nullable = false, length = 255)
    private String flowCanonicalName;

    @Column(name = "target_branch", nullable = false, length = 255)
    private String targetBranch;

    @Column(name = "feature_request", nullable = false, columnDefinition = "TEXT")
    private String featureRequest;

    @Convert(converter = AiSessionModeConverter.class)
    @Column(name = "ai_session_mode", nullable = false, length = 64)
    private AiSessionMode aiSessionMode;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_mode", nullable = false, length = 16)
    private RunPublishMode publishMode;

    @Enumerated(EnumType.STRING)
    @Column(name = "gate_mode", nullable = false, length = 32)
    private RunGateMode gateMode;

    @Column(name = "work_branch", length = 255)
    private String workBranch;

    @Column(name = "env_json", columnDefinition = "TEXT")
    private String envJson;

    @Column(name = "outbound_hooks_json", columnDefinition = "TEXT")
    private String outboundHooksJson;

    @Column(name = "repository_aliases_json", columnDefinition = "TEXT")
    private String repositoryAliasesJson;

    @Column(name = "repository_alias_mapping_json", columnDefinition = "TEXT")
    private String repositoryAliasMappingJson;

    @Column(name = "flow_repository_alias", length = 64)
    private String flowRepositoryAlias;

    @Column(name = "repository_branch_overrides_json", columnDefinition = "TEXT")
    private String repositoryBranchOverridesJson;

    @Column(name = "debug_mode", nullable = false)
    private boolean debugMode;

    @Column(name = "cron_expr", nullable = false, length = 128)
    private String cronExpr;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone;

    @Enumerated(EnumType.STRING)
    @Column(name = "overlap_strategy", nullable = false, length = 32)
    private RunScheduleOverlapStrategy overlapStrategy;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private RunScheduleStatus status;

    @Column(name = "queue_one_pending", nullable = false)
    private boolean queueOnePending;

    @Column(name = "next_fire_at")
    private Instant nextFireAt;

    @Column(name = "last_fire_at")
    private Instant lastFireAt;

    @Column(name = "last_run_id")
    private UUID lastRunId;

    @Column(name = "last_run_status", length = 32)
    private String lastRunStatus;

    @Column(name = "external_gate_bindings_json", columnDefinition = "TEXT")
    private String externalGateBindingsJson;

    @Column(name = "last_launch_error_code", length = 64)
    private String lastLaunchErrorCode;

    @Column(name = "last_launch_error_message", columnDefinition = "TEXT")
    private String lastLaunchErrorMessage;

    @Column(name = "created_by", nullable = false, length = 128)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

package ru.hgd.sdlc.domain.project;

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
@Table(name = "projects")
public class Project {
    public static final UUID DEFAULT_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(length = 2000)
    private String description;

    @Column(name = "rules_bootstrap_markdown")
    private String rulesBootstrapMarkdown;

    @Column(name = "team_id", nullable = false)
    private UUID teamId;

    @Column(name = "scm_provider_id")
    private UUID scmProviderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectStatus status;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "gate_commit_identity_mode", nullable = false, length = 32)
    private GateCommitIdentityMode gateCommitIdentityMode = GateCommitIdentityMode.TECHNICAL;

    @Column(name = "last_run_id")
    private UUID lastRunId;

    @Builder.Default
    @Column(name = "outbound_webhooks_enabled", nullable = false)
    private boolean outboundWebhooksEnabled = false;

    @Column(name = "bench_tasks_dir", length = 2048)
    private String benchTasksDir;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    @PrePersist
    @PreUpdate
    void ensureDefaults() {
        if (teamId == null) {
            teamId = DEFAULT_TEAM_ID;
        }
        if (gateCommitIdentityMode == null) {
            gateCommitIdentityMode = GateCommitIdentityMode.TECHNICAL;
        }
    }
}

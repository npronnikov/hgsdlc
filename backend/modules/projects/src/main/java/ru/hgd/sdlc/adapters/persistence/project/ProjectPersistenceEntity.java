package ru.hgd.sdlc.adapters.persistence.project;

import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "Project")
@Table(name = "projects")
public class ProjectPersistenceEntity {
    public static final UUID DEFAULT_TEAM_ID = Project.DEFAULT_TEAM_ID;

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

    static ProjectPersistenceEntity fromDomain(Project project) {
        return ProjectPersistenceEntity.builder().id(project.getId()).name(project.getName())
                .description(project.getDescription()).rulesBootstrapMarkdown(project.getRulesBootstrapMarkdown())
                .teamId(project.getTeamId()).scmProviderId(project.getScmProviderId()).status(project.getStatus())
                .gateCommitIdentityMode(project.getGateCommitIdentityMode()).lastRunId(project.getLastRunId())
                .outboundWebhooksEnabled(project.isOutboundWebhooksEnabled()).createdAt(project.getCreatedAt())
                .updatedAt(project.getUpdatedAt()).resourceVersion(project.getResourceVersion()).build();
    }

    public Project toDomain() {
        return Project.builder().id(id).name(name).description(description).rulesBootstrapMarkdown(rulesBootstrapMarkdown)
                .teamId(teamId).scmProviderId(scmProviderId).status(status).gateCommitIdentityMode(gateCommitIdentityMode)
                .lastRunId(lastRunId).outboundWebhooksEnabled(outboundWebhooksEnabled).createdAt(createdAt)
                .updatedAt(updatedAt).resourceVersion(resourceVersion).build();
    }
}

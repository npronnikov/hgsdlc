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

    @Column(name = "repo_url", nullable = false, length = 512)
    private String repoUrl;

    @Column(name = "default_branch", nullable = false, length = 255)
    private String defaultBranch;

    @Column(name = "rules_markdown")
    private String rulesMarkdown;

    @Enumerated(EnumType.STRING)
    @Column(name = "rules_materialization_policy", nullable = false, length = 32)
    private ProjectRulesMaterializationPolicy rulesMaterializationPolicy;

    @Column(name = "team_id", nullable = false)
    private UUID teamId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectStatus status;

    @Column(name = "last_run_id")
    private UUID lastRunId;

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
        if (rulesMaterializationPolicy == null) {
            rulesMaterializationPolicy = ProjectRulesMaterializationPolicy.REPO_DEFINED;
        }
    }
}

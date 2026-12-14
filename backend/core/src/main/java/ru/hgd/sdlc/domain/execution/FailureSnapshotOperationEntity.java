package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "failure_snapshot_operations")
public class FailureSnapshotOperationEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "request_key", nullable = false, length = 128)
    private String requestKey;

    @Column(name = "branch_name", nullable = false, length = 255)
    private String branchName;

    @Column(name = "requested_by", nullable = false, length = 255)
    private String requestedBy;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private FailureSnapshotStatus status;

    @Column(name = "repository_states_json", nullable = false, columnDefinition = "TEXT")
    private String repositoryStatesJson;

    @Column(name = "has_unresolved_local_snapshot", nullable = false)
    @Builder.Default
    private boolean hasUnresolvedLocalSnapshot = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

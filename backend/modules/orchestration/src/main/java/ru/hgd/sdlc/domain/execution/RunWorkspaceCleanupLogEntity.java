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
@Table(name = "run_workspace_cleanup_log")
public class RunWorkspaceCleanupLogEntity {
    public record WithOwner(RunWorkspaceCleanupLogEntity log, String workerId) {}

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "cleaned_at", nullable = false)
    private Instant cleanedAt;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "worker_id", length = 160)
    private String workerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "run_status", nullable = false, length = 32)
    private RunStatus runStatus;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, length = 16)
    private WorkspaceCleanupReason reason;

    @Column(name = "triggered_by", nullable = false, length = 128)
    private String triggeredBy;
}

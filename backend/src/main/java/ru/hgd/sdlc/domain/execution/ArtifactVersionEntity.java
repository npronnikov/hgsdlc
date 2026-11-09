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
@Table(name = "artifact_versions")
public class ArtifactVersionEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "node_id", nullable = false, length = 255)
    private String nodeId;

    @Column(name = "artifact_key", nullable = false, length = 255)
    private String artifactKey;

    @Column(name = "node_execution_id")
    private UUID nodeExecutionId;

    @Builder.Default
    @Column(name = "identity_key", nullable = false, length = 36)
    private String identityKey = "legacy";

    @Column(nullable = false, length = 2048)
    private String path;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ArtifactScope scope;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ArtifactKind kind;

    @Column(length = 128)
    private String checksum;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}

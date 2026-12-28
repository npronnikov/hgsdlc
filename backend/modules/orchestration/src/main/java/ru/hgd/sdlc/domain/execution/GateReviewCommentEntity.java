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
@Table(name = "gate_review_comments")
public class GateReviewCommentEntity {
    @Transient
    @Builder.Default
    private java.util.List<GateReviewReplyEntity> replies = java.util.List.of();

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "gate_id", nullable = false, updatable = false)
    private UUID gateId;

    @Column(name = "review_cycle_id", updatable = false)
    private UUID reviewCycleId;

    @Column(name = "author_user_id", nullable = false, updatable = false)
    private UUID authorUserId;

    @Column(name = "author_username", nullable = false, length = 128, updatable = false)
    private String authorUsername;

    @Column(name = "author_role", nullable = false, length = 64, updatable = false)
    private String authorRole;

    @Column(name = "context_type", nullable = false, length = 16, updatable = false)
    private String contextType;

    @Column(name = "artifact_path", length = 2048, updatable = false)
    private String artifactPath;

    @Column(name = "artifact_content_sha256", length = 64, updatable = false)
    private String artifactContentSha256;

    @Column(name = "producer_node_id", length = 255, updatable = false)
    private String producerNodeId;

    @Column(name = "producer_node_execution_id", updatable = false)
    private UUID producerNodeExecutionId;

    @Column(name = "producer_attempt_no", updatable = false)
    private Integer producerAttemptNo;

    @Column(name = "visual_context_json", columnDefinition = "TEXT", updatable = false)
    private String visualContextJson;

    /** Old receipt response JSON has no explicit context_type. */
    public String getContextType() {
        return contextType != null ? contextType : visualContextJson != null ? "VISUAL" : artifactPath != null ? "RUN_ARTIFACT" : repositoryAlias != null ? "CODE" : "GENERAL";
    }

    public boolean hasFileContext() { return !"GENERAL".equals(getContextType()); }

    @PrePersist
    private void initializeContextType() { contextType = getContextType(); }

    @Column(name = "repository_alias", length = 255, updatable = false)
    private String repositoryAlias;

    @Column(name = "file_path", length = 2048, updatable = false)
    private String filePath;

    @Column(name = "diff_side", length = 16, updatable = false)
    private String diffSide;

    @Column(name = "base_sha", length = 64, updatable = false)
    private String baseSha;

    @Column(name = "head_sha", length = 64, updatable = false)
    private String headSha;

    @Column(name = "start_line", updatable = false)
    private Integer startLine;

    @Column(name = "start_column", updatable = false)
    private Integer startColumn;

    @Column(name = "end_line", updatable = false)
    private Integer endLine;

    @Column(name = "end_column", updatable = false)
    private Integer endColumn;

    @Column(name = "selected_text", columnDefinition = "TEXT", updatable = false)
    private String selectedText;

    @Column(name = "body", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "deleted_at")
    private Instant deletedAt;
}

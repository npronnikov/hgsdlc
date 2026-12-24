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
@Table(name = "gate_review_replies")
public class GateReviewReplyEntity {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "gate_id", nullable = false, updatable = false)
    private UUID gateId;

    @Column(name = "root_comment_id", nullable = false, updatable = false)
    private UUID rootCommentId;

    @Column(name = "author_user_id", nullable = false, updatable = false)
    private UUID authorUserId;

    @Column(name = "author_username", nullable = false, updatable = false, length = 128)
    private String authorUsername;

    @Column(name = "author_role", nullable = false, updatable = false, length = 64)
    private String authorRole;

    @Column(name = "body", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "deleted_at")
    private Instant deletedAt;
}

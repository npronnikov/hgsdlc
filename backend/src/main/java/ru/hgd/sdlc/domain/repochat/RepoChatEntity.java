package ru.hgd.sdlc.domain.repochat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Чат по репозиторию: владелец, снимок репозитория проекта на момент создания и статус рабочей копии. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "repo_chats")
public class RepoChatEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "repository_alias", nullable = false, updatable = false, length = 128)
    private String repositoryAlias;

    @Column(name = "repo_url", nullable = false, updatable = false, length = 2048)
    private String repoUrl;

    @Column(name = "base_branch", nullable = false, updatable = false)
    private String baseBranch;

    @Column(name = "base_head_sha", length = 64)
    private String baseHeadSha;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RepoChatStatus status;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(length = 200)
    private String title;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;
}

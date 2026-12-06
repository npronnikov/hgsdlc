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

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "repo_chat_messages")
public class RepoChatMessageEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "chat_id", nullable = false, updatable = false)
    private UUID chatId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private RepoChatMessageRole role;

    @Enumerated(EnumType.STRING)
    @Column(length = 8)
    private RepoChatMode mode;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "error_flag", nullable = false)
    private boolean errorFlag;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

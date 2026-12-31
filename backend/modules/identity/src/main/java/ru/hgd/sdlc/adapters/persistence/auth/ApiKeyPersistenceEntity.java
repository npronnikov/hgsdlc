package ru.hgd.sdlc.adapters.persistence.auth;

import jakarta.persistence.*;
import lombok.NoArgsConstructor;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Entity(name = "ApiKeyEntity")
@Table(name = "api_keys")
@NoArgsConstructor
public class ApiKeyPersistenceEntity {
    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(name = "key_prefix", nullable = false, unique = true, length = 16)
    private String keyPrefix;

    @Column(name = "key_hash", nullable = false)
    private String keyHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "key_type", length = 16, updatable = false)
    private ApiKeyActor.Type keyType;

    @Column(name = "actor_user_id", updatable = false)
    private UUID actorUserId;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "api_key_allowed_projects", joinColumns = @JoinColumn(name = "api_key_id"))
    @Column(name = "project_id")
    private Set<String> allowedProjectIds = new HashSet<>();

    static ApiKeyPersistenceEntity fromDomain(ApiKeyEntity key) {
        ApiKeyPersistenceEntity entity = new ApiKeyPersistenceEntity();
        entity.id = key.getId();
        entity.keyType = key.getKeyType();
        entity.actorUserId = key.getActorUserId();
        entity.name = key.getName();
        entity.keyPrefix = key.getKeyPrefix();
        entity.keyHash = key.getKeyHash();
        entity.expiresAt = key.getExpiresAt();
        entity.revokedAt = key.getRevokedAt();
        entity.lastUsedAt = key.getLastUsedAt();
        entity.createdAt = key.getCreatedAt();
        entity.createdBy = key.getCreatedBy();
        entity.allowedProjectIds = new HashSet<>(key.getAllowedProjectIds());
        return entity;
    }

    public ApiKeyEntity toDomain() {
        var actor = keyType == null && revokedAt != null ? null : new ApiKeyActor(keyType, actorUserId);
        var key = new ApiKeyEntity(id, name, keyPrefix, keyHash, expiresAt, createdAt, createdBy,
                allowedProjectIds, actor, revokedAt);
        key.markUsed(lastUsedAt);
        return key;
    }
}

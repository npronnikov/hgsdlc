package ru.hgd.sdlc.domain.auth;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "api_keys")
public class ApiKeyEntity {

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

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "api_key_allowed_projects", joinColumns = @JoinColumn(name = "api_key_id"))
    @Column(name = "project_id")
    private Set<String> allowedProjectIds = new HashSet<>();

    public ApiKeyEntity() {}

    public ApiKeyEntity(UUID id, String name, String keyPrefix, String keyHash,
                        Instant expiresAt, Instant createdAt, String createdBy,
                        Set<String> allowedProjectIds) {
        this.id = id;
        this.name = name;
        this.keyPrefix = keyPrefix;
        this.keyHash = keyHash;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
        this.allowedProjectIds = new HashSet<>(allowedProjectIds);
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getKeyPrefix() { return keyPrefix; }
    public String getKeyHash() { return keyHash; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRevokedAt() { return revokedAt; }
    public Instant getLastUsedAt() { return lastUsedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }
    public Set<String> getAllowedProjectIds() { return allowedProjectIds; }

    public void revoke(Instant at) { this.revokedAt = at; }

    /** Редактирование списка проектов ключа: замена целиком, пустой набор запрещён сервисом. */
    public void updateAllowedProjectIds(java.util.Set<String> projectIds) {
        this.allowedProjectIds = new java.util.HashSet<>(projectIds);
    }
    public void markUsed(Instant at) { this.lastUsedAt = at; }

    public boolean isActive(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }
}

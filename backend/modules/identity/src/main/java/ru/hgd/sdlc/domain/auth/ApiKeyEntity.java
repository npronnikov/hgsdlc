package ru.hgd.sdlc.domain.auth;


import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class ApiKeyEntity {

    private UUID id;

    private String name;

    private String keyPrefix;

    private String keyHash;

    private Instant expiresAt;

    private Instant revokedAt;

    private Instant lastUsedAt;

    private Instant createdAt;

    private String createdBy;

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

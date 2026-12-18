package ru.hgd.sdlc.adapters.persistence.externalgate;

import ru.hgd.sdlc.domain.externalgate.*;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Командная конфигурация внешнего адаптера: строковый ID вида
 * {@code jenkins@payments_team}, provider config только как YAML (единственное
 * представление), секрет — opaque ссылкой secret_ref, значение никогда в БД.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "ExternalAdapterConfigEntity")
@Table(name = "external_adapter_config")
public class ExternalAdapterPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false, length = 194)
    private String id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "provider_type", nullable = false, length = 64)
    private String providerType;

    @Column(name = "display_name", nullable = false, length = 160)
    private String displayName;

    @Column(name = "active_display_name", length = 160)
    private String activeDisplayName;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "secret_deleted_at")
    private Instant secretDeletedAt;

    @Column(name = "config_yaml", nullable = false, columnDefinition = "text")
    private String configYaml;

    @Column(name = "config_sha256", nullable = false, length = 64)
    private String configSha256;

    @Column(name = "secret_ref", nullable = false, length = 255)
    private String secretRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    @Builder.Default
    private ExternalAdapterStatus status = ExternalAdapterStatus.PROVISIONING;

    /** Механизм получения результата гейта: из БД, а не из YAML провайдера. */
    @Enumerated(EnumType.STRING)
    @Column(name = "completion_mode", nullable = false, length = 16)
    @Builder.Default
    private ExternalGateCompletionMode completionMode = ExternalGateCompletionMode.POLLING;

    @Column(name = "completion_timeout_seconds", nullable = false)
    @Builder.Default
    private int completionTimeoutSeconds = 2700;

    @Column(name = "callback_token_hash", length = 64)
    private String callbackTokenHash;

    @Column(name = "callback_token_issued_at")
    private Instant callbackTokenIssuedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    @PrePersist
    @PreUpdate
    void synchronizeActiveDisplayName() {
        activeDisplayName = deletedAt == null ? displayName : null;
    }

    public static ExternalAdapterPersistenceEntity fromDomain(ExternalAdapterConfigEntity value) {
        return ExternalAdapterPersistenceEntity.builder()
                .id(value.getId())
                .projectId(value.getProjectId())
                .providerType(value.getProviderType())
                .displayName(value.getDisplayName())
                .activeDisplayName(value.getActiveDisplayName())
                .deletedAt(value.getDeletedAt())
                .secretDeletedAt(value.getSecretDeletedAt())
                .configYaml(value.getConfigYaml())
                .configSha256(value.getConfigSha256())
                .secretRef(value.getSecretRef())
                .status(value.getStatus())
                .completionMode(value.getCompletionMode())
                .completionTimeoutSeconds(value.getCompletionTimeoutSeconds())
                .callbackTokenHash(value.getCallbackTokenHash())
                .callbackTokenIssuedAt(value.getCallbackTokenIssuedAt())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .resourceVersion(value.getResourceVersion())
                .build();
    }

    public ExternalAdapterConfigEntity toDomain() {
        return ExternalAdapterConfigEntity.builder()
                .id(id)
                .projectId(projectId)
                .providerType(providerType)
                .displayName(displayName)
                .activeDisplayName(activeDisplayName)
                .deletedAt(deletedAt)
                .secretDeletedAt(secretDeletedAt)
                .configYaml(configYaml)
                .configSha256(configSha256)
                .secretRef(secretRef)
                .status(status)
                .completionMode(completionMode)
                .completionTimeoutSeconds(completionTimeoutSeconds)
                .callbackTokenHash(callbackTokenHash)
                .callbackTokenIssuedAt(callbackTokenIssuedAt)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .resourceVersion(resourceVersion)
                .build();
    }
}

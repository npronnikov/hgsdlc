package ru.hgd.sdlc.domain.externalgate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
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
@Entity
@Table(name = "external_adapter_config")
public class ExternalAdapterConfigEntity {
    @Id
    @Column(nullable = false, updatable = false, length = 194)
    private String id;

    @Column(name = "team_id", nullable = false, updatable = false)
    private UUID teamId;

    @Column(name = "provider_type", nullable = false, length = 64)
    private String providerType;

    @Column(name = "display_name", nullable = false, length = 160)
    private String displayName;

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

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

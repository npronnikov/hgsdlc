package ru.hgd.sdlc.domain.project;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * Именованная конфигурация запуска уровня проекта: артефакт-репозиторий, режим
 * публикации/гейта и явные привязки адаптеров внешних гейтов. Ключ — имя в
 * рамках проекта; применяется в консоль запуска явным выбором из поиска, а не
 * автоматически. Секретов не содержит (только ID конфигураций адаптеров).
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "project_launch_profile")
public class ProjectLaunchProfileEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    /** Имя конфигурации, уникально в рамках проекта (1..128, без переводов строк). */
    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "flow_canonical_name", nullable = false, length = 194)
    private String flowCanonicalName;

    @Column(name = "flow_repository_alias", length = 255)
    private String flowRepositoryAlias;

    @Column(name = "publish_mode", nullable = false, length = 32)
    private String publishMode;

    @Column(name = "gate_mode", nullable = false, length = 32)
    private String gateMode;

    /** JSON-мапа node_id внешнего гейта → id конфигурации адаптера. */
    @Column(name = "external_gate_bindings_json", columnDefinition = "text")
    private String externalGateBindingsJson;

    @Column(name = "shared_with_product_owner", nullable = false)
    private boolean sharedWithProductOwner;

    @Column(name = "product_owner_repository_alias", length = 255)
    private String productOwnerRepositoryAlias;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private UUID createdByUserId;

    @Column(name = "created_by_username", nullable = false, updatable = false, length = 128)
    private String createdByUsername;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}

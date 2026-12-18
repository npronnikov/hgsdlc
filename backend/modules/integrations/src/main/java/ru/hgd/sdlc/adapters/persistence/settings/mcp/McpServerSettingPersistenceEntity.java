package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import ru.hgd.sdlc.domain.settings.mcp.*;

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

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "McpServerSettingEntity")
@Table(name = "mcp_server_settings")
public class McpServerSettingPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id")
    private UUID projectId;

    @Column(name = "canonical_name", nullable = false, length = 255)
    private String canonicalName;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private boolean enabled;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private McpTransport transport;

    @Column(name = "config_json", nullable = false, columnDefinition = "TEXT")
    private String configJson;

    @Column(name = "required_env_json", nullable = false, columnDefinition = "TEXT")
    private String requiredEnvJson;

    @Column(name = "created_by", length = 255)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private Long resourceVersion;

    public static McpServerSettingPersistenceEntity fromDomain(McpServerSettingEntity value) {
        return McpServerSettingPersistenceEntity.builder()
                .id(value.getId())
                .projectId(value.getProjectId())
                .canonicalName(value.getCanonicalName())
                .description(value.getDescription())
                .enabled(value.isEnabled())
                .transport(value.getTransport())
                .configJson(value.getConfigJson())
                .requiredEnvJson(value.getRequiredEnvJson())
                .createdBy(value.getCreatedBy())
                .createdAt(value.getCreatedAt())
                .updatedBy(value.getUpdatedBy())
                .updatedAt(value.getUpdatedAt())
                .resourceVersion(value.getResourceVersion())
                .build();
    }

    public McpServerSettingEntity toDomain() {
        return McpServerSettingEntity.builder()
                .id(id)
                .projectId(projectId)
                .canonicalName(canonicalName)
                .description(description)
                .enabled(enabled)
                .transport(transport)
                .configJson(configJson)
                .requiredEnvJson(requiredEnvJson)
                .createdBy(createdBy)
                .createdAt(createdAt)
                .updatedBy(updatedBy)
                .updatedAt(updatedAt)
                .resourceVersion(resourceVersion)
                .build();
    }
}

package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import ru.hgd.sdlc.domain.settings.mcp.*;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
@Entity(name = "McpServerSecretEntity")
@Table(name = "mcp_server_secrets")
public class McpServerSecretPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "server_id", nullable = false)
    private UUID serverId;

    @Column(name = "binding_key", nullable = false, length = 512)
    private String bindingKey;

    @Column(name = "secret_value", nullable = false, columnDefinition = "TEXT")
    private String secretValue;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static McpServerSecretPersistenceEntity fromDomain(McpServerSecretEntity value) {
        return McpServerSecretPersistenceEntity.builder()
                .id(value.getId())
                .serverId(value.getServerId())
                .bindingKey(value.getBindingKey())
                .secretValue(value.getSecretValue())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .build();
    }

    public McpServerSecretEntity toDomain() {
        return McpServerSecretEntity.builder()
                .id(id)
                .serverId(serverId)
                .bindingKey(bindingKey)
                .secretValue(secretValue)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }
}

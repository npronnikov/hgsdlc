package ru.hgd.sdlc.domain.settings.mcp;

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
public class McpServerSettingEntity {
    private UUID id;

    private UUID projectId;

    private String canonicalName;

    private String description;

    private boolean enabled;

    private McpTransport transport;

    private String configJson;

    private String requiredEnvJson;

    private String createdBy;

    private Instant createdAt;

    private String updatedBy;

    private Instant updatedAt;

    private Long resourceVersion;
}

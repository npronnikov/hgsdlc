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
public class McpServerSecretEntity {
    private UUID id;

    private UUID serverId;

    private String bindingKey;

    private String secretValue;

    private Instant createdAt;

    private Instant updatedAt;
}

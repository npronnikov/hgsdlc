package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

public record DiagnoseMcpServerCommand(
        @JsonProperty("canonical_name") String canonicalName,
        JsonNode config,
        @JsonProperty("server_id") UUID serverId,
        @JsonProperty("approve_for_this_check") boolean approveForThisCheck) {
}

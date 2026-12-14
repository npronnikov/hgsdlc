package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;

public record McpRunWarning(
        @JsonProperty("node_id") String nodeId,
        @JsonProperty("mcp_ref") String mcpRef,
        @JsonProperty("code") String code,
        @JsonProperty("message") String message
) {
}

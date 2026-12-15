package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.annotation.JsonProperty;

public record McpRefIssue(
        @JsonProperty("node_id") String nodeId,
        @JsonProperty("mcp_ref") String mcpRef,
        String code,
        String severity
) {
    public McpRefIssue(String nodeId, String mcpRef, String code) {
        this(nodeId, mcpRef, code, "BLOCKING");
    }

    public boolean isBlocking() {
        return !"WARNING".equals(severity);
    }
}

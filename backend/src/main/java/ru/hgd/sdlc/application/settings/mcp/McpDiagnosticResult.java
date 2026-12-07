package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpDiagnosticResult(boolean success, @JsonProperty("tool_count") Integer toolCount,
                                  String stage, String error, String output, String agent,
                                  @JsonProperty("approval_available") @JsonInclude(JsonInclude.Include.NON_DEFAULT)
                                  boolean approvalAvailable) {
    public static McpDiagnosticResult success(int count) {
        return new McpDiagnosticResult(true, count, null, null, null, null, false);
    }

    public static McpDiagnosticResult connected() {
        return new McpDiagnosticResult(true, null, null, null, null, null, false);
    }

    public static McpDiagnosticResult failure(String stage, String error) {
        return new McpDiagnosticResult(false, null, stage, error, null, null, false);
    }

    public static McpDiagnosticResult approvalRequired(String message) {
        return new McpDiagnosticResult(false, null, "APPROVAL", message, null, null, true);
    }

    public McpDiagnosticResult withAgentResponse(String agent, String output) {
        return new McpDiagnosticResult(success, toolCount, stage, error, output, agent, approvalAvailable);
    }
}

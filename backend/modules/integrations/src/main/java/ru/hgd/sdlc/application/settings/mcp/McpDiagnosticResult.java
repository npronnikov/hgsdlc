package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpDiagnosticResult(boolean success,
                                  String stage, @JsonProperty("error_code") String errorCode,
                                  String error, String agent) {
    public static McpDiagnosticResult connected() {
        return new McpDiagnosticResult(true, null, null, null, null);
    }

    public static McpDiagnosticResult failure(String stage, String code) {
        return new McpDiagnosticResult(false, stage, code, null, null);
    }

    public static McpDiagnosticResult invalidConfig(String detail) {
        return new McpDiagnosticResult(false, "CONFIGURATION", null, detail, null);
    }

    public static McpDiagnosticResult unconfirmed() {
        return failure("AGENT_STATUS", null);
    }

    public static McpDiagnosticResult unsupportedVersion() {
        return failure("UNSUPPORTED", "UNSUPPORTED_VERSION");
    }

    public McpDiagnosticResult withAgent(String agent) {
        return new McpDiagnosticResult(success, stage, errorCode, error, agent);
    }
}

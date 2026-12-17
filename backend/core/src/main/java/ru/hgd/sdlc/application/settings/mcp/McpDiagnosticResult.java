package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpDiagnosticResult(boolean success,
                                  String stage, @JsonProperty("error_code") String errorCode,
                                  String error, String agent,
                                  @JsonProperty("approval_available") @JsonInclude(JsonInclude.Include.NON_DEFAULT)
                                  boolean approvalAvailable) {
    public static McpDiagnosticResult connected() {
        return new McpDiagnosticResult(true, null, null, null, null, false);
    }

    public static McpDiagnosticResult failure(String stage, String code) {
        return new McpDiagnosticResult(false, stage, code, null, null, false);
    }

    public static McpDiagnosticResult invalidConfig(String detail) {
        return new McpDiagnosticResult(false, "CONFIGURATION", null, detail, null, false);
    }

    public static McpDiagnosticResult unconfirmed() {
        return failure("AGENT_STATUS", null);
    }

    public static McpDiagnosticResult unsupportedVersion() {
        return failure("UNSUPPORTED", "UNSUPPORTED_VERSION");
    }

    public static McpDiagnosticResult approvalRequired() {
        return new McpDiagnosticResult(false, "APPROVAL", "APPROVAL_PENDING", null, null, true);
    }

    public McpDiagnosticResult withAgent(String agent, boolean administrator) {
        return new McpDiagnosticResult(success, stage, errorCode, error, agent,
                administrator && approvalAvailable);
    }
}

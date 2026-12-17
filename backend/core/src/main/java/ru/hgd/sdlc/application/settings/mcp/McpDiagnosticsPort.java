package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;

import java.time.Duration;
import java.util.Map;

public interface McpDiagnosticsPort {
    McpDiagnosticResult diagnose(String serverName, McpRunSnapshot.Setting setting, Map<String, String> environment,
                                 boolean administrator, boolean approveForThisCheck, Duration timeout);
}

package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class CodexMcpDiagnostics implements AgentMcpProbe {
    private final ObjectMapper json;

    @Override
    public boolean supports(String agent) {
        return "codex".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        return AcpMcpSession.check(json, request, request.workspace(), List.of(), Map.of());
    }
}

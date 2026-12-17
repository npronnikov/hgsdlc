package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

@Component
@RequiredArgsConstructor
public class QwenMcpDiagnostics implements AgentMcpProbe {
    private final ObjectMapper json;
    private static final String STATUS = "qwen/status/workspace/mcp";

    @Override
    public boolean supports(String agent) {
        return "qwen".equals(agent) || "gigacode".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        Process process = request.start(List.of(), isolatedEnvironment(request));
        try (var rpc = new NativeMcpProcess(json, request, process)) {
            // The workspace extension only needs ACP initialize. Opening a session starts MCP twice.
            var init = rpc.call("initialize", Map.of("protocolVersion", 1, "clientCapabilities", Map.of(),
                    "clientInfo", Map.of("name", "hgsdlc-backend", "version", "0.1.0")));
            if (init.path("protocolVersion").asInt() != 1) return McpDiagnosticResult.unsupportedVersion();
            return inspect(request, rpc, init.at("/agentInfo/name").asText());
        } catch (NativeMcpProcess.RpcError error) {
            return error.result;
        }
    }

    private static McpDiagnosticResult inspect(Request request, NativeMcpProcess rpc, String agentName)
            throws InterruptedException, TimeoutException, IOException {
        String cwd = request.workspace().toString();
        String expectedAgent = "gigacode".equals(request.agent()) ? "gigacode" : "qwen-code";
        boolean restarted = false;
        boolean approvalRequested = false;
        while (true) {
            var response = rpc.call(STATUS, Map.of("cwd", cwd));
            JsonNode server = response.path("initialized").asBoolean()
                    ? AgentMcpProbe.findServer(response.path("servers"), request.serverName()) : null;
            if (server == null || server.path("disabled").asBoolean() || server.hasNonNull("disabledReason")
                    || server.hasNonNull("configOrigin") && !"workspace_settings".equals(server.path("configOrigin").textValue())) {
                return McpDiagnosticResult.unconfirmed();
            }
            String approval = server.path("approvalState").asText("");
            if ("pending".equals(approval)) {
                if (approvalRequested || !"workspace_settings".equals(server.path("configOrigin").textValue())) {
                    return McpDiagnosticResult.failure("APPROVAL", "APPROVAL_PENDING");
                }
                if (!expectedAgent.equals(agentName)
                        || !request.workspace().toRealPath().toString().equals(response.path("workspaceCwd").textValue())) {
                    return McpDiagnosticResult.failure("APPROVAL", "APPROVAL_DENIED");
                }
                if (!request.approveForThisCheck()) return McpDiagnosticResult.approvalRequired();
                approvalRequested = true;
                var managed = rpc.call("qwen/control/workspace/mcp/manage",
                        Map.of("cwd", cwd, "serverName", request.serverName(), "action", "approve"));
                if (!managed.path("ok").asBoolean()
                        || !request.serverName().equals(managed.path("serverName").textValue())
                        || !"approve".equals(managed.path("action").textValue())) {
                    return McpDiagnosticResult.failure("APPROVAL", "APPROVAL_DENIED");
                }
                continue;
            }
            if (!approval.isEmpty() && !"approved".equals(approval)) {
                return McpDiagnosticResult.failure("APPROVAL", "APPROVAL_DENIED");
            }
            if (server.path("requiresAuth").asBoolean()) {
                return McpDiagnosticResult.failure("AGENT_STATUS", "AUTH_REQUIRED");
            }
            switch (server.path("mcpStatus").asText()) {
                case "connected" -> {
                    return McpDiagnosticResult.connected();
                }
                case "connecting" -> Thread.sleep(Math.min(100, request.remaining().toMillis()));
                case "disconnected" -> {
                    if (restarted) {
                        return McpDiagnosticResult.unconfirmed();
                    }
                    rpc.call("qwen/control/workspace/mcp/restart", Map.of("cwd", cwd, "serverName", request.serverName()));
                    restarted = true;
                }
                default -> {
                    return McpDiagnosticResult.unconfirmed();
                }
            }
        }
    }

    private Map<String, String> isolatedEnvironment(Request request) throws IOException {
        Path userHome = Files.createTempDirectory(request.workspace(), ".agent-");
        Path home = Files.createDirectory(userHome.resolve("." + request.agent()));
        if ("gigacode".equals(request.agent())) {
            return Map.of("GIGACODE_HOME", home.toString(), "QWEN_HOME", home.toString(),
                    "GIGACODE_RUNTIME_DIR", home.toString(), "QWEN_RUNTIME_DIR", home.toString(),
                    "QWEN_CODE_MCP_APPROVALS_PATH", home.resolve("mcpApprovals.json").toString());
        }
        return Map.of("QWEN_HOME", home.toString(),
                "QWEN_RUNTIME_DIR", home.toString(),
                "QWEN_CODE_MCP_APPROVALS_PATH", home.resolve("mcpApprovals.json").toString());
    }
}

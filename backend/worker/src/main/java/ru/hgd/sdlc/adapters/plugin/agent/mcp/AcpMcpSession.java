package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One ACP session and one local /mcp command. Only the status of the requested server leaves the worker. */
final class AcpMcpSession {
    private static final int MAX_REPORT = 256 * 1024;
    private static final Pattern CONNECTED_COUNT = Pattern.compile("\\b[1-9][0-9]* connected\\b");
    private JsonNode commands;
    private final StringBuilder report = new StringBuilder();

    static McpDiagnosticResult check(ObjectMapper json, AgentMcpProbe.Request request, Path cwd,
                                     List<Map<String, ?>> servers, Map<String, String> overrides) throws Exception {
        var process = request.start(List.of(), overrides);
        try (var rpc = new NativeMcpProcess(json, request, process)) {
            return new AcpMcpSession().inspect(rpc, request, cwd, servers);
        } catch (NativeMcpProcess.RpcError error) {
            return error.code == -32000 ? McpDiagnosticResult.failure("AGENT_STATUS", "AGENT_AUTH_REQUIRED") : error.result;
        }
    }

    private McpDiagnosticResult inspect(NativeMcpProcess rpc, AgentMcpProbe.Request request, Path cwd,
                                        List<Map<String, ?>> servers) throws Exception {
        var init = rpc.call("initialize", Map.of("protocolVersion", 1, "clientCapabilities", Map.of(),
                "clientInfo", Map.of("name", "hgsdlc-backend", "version", "0.1.0")));
        String bridge = "codex".equals(request.agent()) ? "codex-acp" : "claude-agent-acp";
        if (init.path("protocolVersion").asInt() != 1
                || !("@agentclientprotocol/" + bridge).equals(init.at("/agentInfo/name").textValue())) {
            return McpDiagnosticResult.unsupportedVersion();
        }
        if (!servers.isEmpty() && "http".equals(servers.getFirst().get("type"))
                && !init.at("/agentCapabilities/mcpCapabilities/http").asBoolean()) {
            return McpDiagnosticResult.unsupportedVersion();
        }
        var session = rpc.call("session/new", Map.of("cwd", cwd.toString(), "mcpServers", servers),
                this::rememberCommands);
        String id = session.path("sessionId").textValue();
        if (id == null || id.isBlank()) return McpDiagnosticResult.unconfirmed();

        // Without an advertised slash command the same text could be sent to a model.
        while (commands == null || !id.equals(commands.path("sessionId").textValue())) {
            rememberCommands(rpc.nextSessionUpdate());
        }
        var available = commands.at("/update/availableCommands");
        if (AgentMcpProbe.findServer(available, "mcp") == null) return McpDiagnosticResult.unsupportedVersion();

        var turn = rpc.call("session/prompt", Map.of("sessionId", id,
                "prompt", List.of(Map.of("type", "text", "text", "/mcp"))), params -> {
            if (!id.equals(params.path("sessionId").textValue())) return;
            var update = params.path("update");
            if (!"agent_message_chunk".equals(update.path("sessionUpdate").textValue())
                    || !"text".equals(update.at("/content/type").textValue())) return;
            var text = update.at("/content/text").textValue();
            if (text == null || report.length() + text.length() > MAX_REPORT) {
                throw new IllegalStateException("Invalid MCP report");
            }
            report.append(text);
        });
        if (!"end_turn".equals(turn.path("stopReason").textValue())) return McpDiagnosticResult.unconfirmed();
        return status(request.serverName());
    }

    private void rememberCommands(JsonNode params) {
        if ("available_commands_update".equals(params.at("/update/sessionUpdate").textValue())) commands = params;
    }

    private McpDiagnosticResult status(String name) {
        String target = "- `" + name + "`";
        String group = "";
        McpDiagnosticResult found = null;
        var lines = report.toString().lines().iterator();
        if (!lines.hasNext()) return McpDiagnosticResult.unconfirmed();
        String summary = lines.next();
        if (!summary.startsWith("**MCP servers:** ")) return McpDiagnosticResult.unconfirmed();
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.startsWith("**MCP servers:**")) return McpDiagnosticResult.unconfirmed();
            if (!line.startsWith("- `")) {
                group = line;
                continue;
            }
            if (!(line.equals(target) || line.startsWith(target + ": "))) continue;
            if (found != null) return McpDiagnosticResult.unconfirmed();
            found = switch (group) {
                case "**Connected**" -> CONNECTED_COUNT.matcher(summary).find()
                        && line.substring(target.length()).matches(": [0-9]+ tools?")
                        ? McpDiagnosticResult.connected() : McpDiagnosticResult.unconfirmed();
                case "**Needs authentication**" -> McpDiagnosticResult.failure("AGENT_STATUS", "AUTH_REQUIRED");
                default -> McpDiagnosticResult.unconfirmed();
            };
        }
        return found == null ? McpDiagnosticResult.unconfirmed() : found;
    }
}

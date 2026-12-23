package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One ACP session with one server. Only the status of the requested server leaves the worker. */
final class AcpMcpSession {
    private static final Pattern CONNECTED_COUNT = Pattern.compile("\\b[1-9][0-9]* connected\\b");

    McpDiagnosticResult inspect(AcpClientSideConnection rpc, AgentMcpProbe.Request request, AcpMcpServer server)
            throws Exception {
        rpc.initialize(request.remaining());
        String bridge = rpc.agentName();
        boolean expected = switch (request.agent()) {
            case "codex" -> "@agentclientprotocol/codex-acp".equals(bridge);
            case "claude" -> "@agentclientprotocol/claude-agent-acp".equals(bridge);
            case "qwen" -> "qwen-code".equals(bridge);
            case "gigacode" -> "gigacode".equals(bridge);
            default -> false;
        };
        if (!expected) return McpDiagnosticResult.unsupportedVersion();
        String id = rpc.newSession(request.workspace(), List.of(server), request.remaining()).sessionId();
        if (id == null || id.isBlank()) return McpDiagnosticResult.unconfirmed();
        if ("gigacode".equals(request.agent())) return gigaCodeStatus(rpc, request, id);
        if ("qwen".equals(request.agent())) {
            return sessionStatus(rpc, request, id);
        }

        // Without an advertised slash command the same text could be sent to a model.
        var available = rpc.availableCommands(id, request.remaining());
        if (findByName(available, "mcp") == null) return McpDiagnosticResult.unsupportedVersion();

        var turn = rpc.prompt(id, "/mcp", AcpTurnPolicy.ASK_AGENT, null, request.remaining());
        if (!"end_turn".equals(turn.stopReason())) return McpDiagnosticResult.unconfirmed();
        return status(request.serverName(), turn.text());
    }

    // GigaCode reports the tools bound to this session, but has no session/resources status.
    // Discovery is asynchronous. An empty inventory alone cannot prove a connection.
    private McpDiagnosticResult gigaCodeStatus(AcpClientSideConnection rpc, AgentMcpProbe.Request request, String id)
            throws Exception {
        String prefix = request.serverName() + "__";
        while (true) {
            var context = rpc.request("qwen/status/session/context_usage",
                    Map.of("sessionId", id, "detail", true), request.remaining());
            var tools = context.at("/usage/mcpTools");
            if (!id.equals(context.path("sessionId").textValue()) || !tools.isArray()) {
                return McpDiagnosticResult.unconfirmed();
            }
            for (var tool : tools) {
                String name = tool.path("name").asText();
                if (name.startsWith(prefix) && name.length() > prefix.length()) return McpDiagnosticResult.connected();
            }
            if (request.remaining().toMillis() <= 500) {
                return McpDiagnosticResult.failure("AGENT_STATUS", "NO_VISIBLE_TOOLS");
            }
            Thread.sleep(250);
        }
    }

    // Workspace status does not include servers supplied in session/new.
    private McpDiagnosticResult sessionStatus(AcpClientSideConnection rpc, AgentMcpProbe.Request request, String id)
            throws Exception {
        while (true) {
            var resources = rpc.request("qwen/status/session/resources", Map.of("sessionId", id), request.remaining());
            if (!id.equals(resources.path("sessionId").asText())) return McpDiagnosticResult.unconfirmed();
            var mcp = resources.path("mcp");
            var server = findByName(mcp.path("servers"), request.serverName());
            if (server != null) {
                if (!"runtime".equals(server.path("configOrigin").asText()) || server.path("disabled").asBoolean()
                        || server.hasNonNull("disabledReason")) return McpDiagnosticResult.unconfirmed();
                if (server.path("requiresAuth").asBoolean()) return McpDiagnosticResult.failure("AGENT_STATUS", "AUTH_REQUIRED");
                if ("connected".equals(server.path("mcpStatus").asText()) && mcp.path("initialized").asBoolean()) {
                    return McpDiagnosticResult.connected();
                }
            }
            String state = mcp.path("discoveryState").asText();
            if (!"in_progress".equals(state) && !"not_started".equals(state)) return McpDiagnosticResult.unconfirmed();
            Thread.sleep(Math.min(100, request.remaining().toMillis()));
        }
    }

    private JsonNode findByName(JsonNode servers, String name) {
        if (servers.isArray()) {
            for (var server : servers) {
                if (name.equals(server.path("name").textValue())) return server;
            }
        }
        return null;
    }

    private McpDiagnosticResult status(String name, String report) {
        String target = "- `" + name + "`";
        String group = "";
        McpDiagnosticResult found = null;
        var lines = report.lines().iterator();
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

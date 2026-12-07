package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class ClaudeMcpDiagnostics implements AgentMcpProbe {
    private static final Pattern BRIDGE_PACKAGE = Pattern.compile("@agentclientprotocol/claude-agent-acp(?:@[\\w.-]+)?");
    private final ObjectMapper json;

    public ClaudeMcpDiagnostics(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(String agent) {
        return "claude".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        var bridge = bridgeCommand(request.launchCommand());
        if (bridge.isEmpty()) {
            return McpDiagnosticResult.failure("UNSUPPORTED",
                    "Configure claude-agent-acp as the runtime launch command to check Claude MCP.");
        }
        var command = new ArrayList<>(bridge);
        command.addAll(List.of("--cli", "-p", "--input-format", "stream-json", "--output-format", "stream-json",
                "--verbose", "--no-session-persistence"));
        command.addAll(request.cliArgs());
        Process process = request.start(command, Map.of());
        try (var stdout = NativeMcpProcess.stdout(process)) {
            return checkSession(request, stdout, process.getOutputStream());
        }
    }

    McpDiagnosticResult checkSession(Request request, Reader stdout, OutputStream stdin) throws Exception {
        send(stdin, "init", "initialize");
        try (MappingIterator<JsonNode> messages = json.readerFor(JsonNode.class).readValues(stdout)) {
            JsonNode init = receive(messages, "init");
            if (!"success".equals(init.path("subtype").asText())) {
                request.recordOutput(init);
                if ("unsupported".equals(init.path("subtype").asText())) {
                    return McpDiagnosticResult.failure("UNSUPPORTED",
                            "The configured claude-agent-acp bridge does not support --cli.");
                }
                return McpDiagnosticResult.failure("AGENT_STATUS", "Claude could not initialize its control session.");
            }
            int sequence = 0;
            while (true) {
                request.remaining();
                String id = "status-" + sequence++;
                send(stdin, id, "mcp_status");
                JsonNode reply = receive(messages, id);
                JsonNode servers = reply.path("response").path("mcpServers");
                if (!"success".equals(reply.path("subtype").asText()) || !servers.isArray()) {
                    request.recordOutput(reply);
                    return McpDiagnosticResult.failure("UNSUPPORTED", "Claude did not return an MCP status response.");
                }
                JsonNode target = null;
                for (JsonNode server : servers) {
                    if (request.serverName().equals(server.path("name").textValue())) {
                        target = server;
                        break;
                    }
                }
                if (target == null) {
                    return McpDiagnosticResult.failure("AGENT_STATUS", "Claude did not report the configured MCP server.");
                }
                request.recordOutput(target);
                String state = target.path("status").asText("unknown");
                if ("connected".equals(state)) {
                    // Claude also returns [] when tools/list fails after a successful handshake.
                    var tools = target.path("tools");
                    return tools.isArray() && !tools.isEmpty() ? McpDiagnosticResult.success(tools.size())
                            : McpDiagnosticResult.connected();
                }
                if (!"pending".equals(state)) {
                    return McpDiagnosticResult.failure("AGENT_STATUS", "Claude MCP status " + state
                            + (target.hasNonNull("error") ? " (" + target.path("error").asText() + ")" : ""));
                }
                Thread.sleep(Math.min(150, request.remaining().toMillis()));
            }
        }
    }

    private void send(OutputStream input, String id, String subtype) throws IOException {
        var request = json.createObjectNode().put("type", "control_request").put("request_id", id);
        request.putObject("request").put("subtype", subtype);
        input.write(json.writeValueAsBytes(request));
        input.write('\n');
        input.flush();
    }

    private JsonNode receive(MappingIterator<JsonNode> messages, String id) throws IOException {
        while (messages.hasNextValue()) {
            JsonNode message = messages.nextValue();
            if (message.has("jsonrpc")) {
                // Older ACP bridges can ignore --cli and stay in JSON-RPC mode.
                return json.createObjectNode().put("subtype", "unsupported");
            }
            JsonNode response = message.path("response");
            if ("control_response".equals(message.path("type").asText())
                    && id.equals(response.path("request_id").textValue())) {
                return response;
            }
        }
        throw new IOException("Claude exited before reporting its MCP status.");
    }

    private List<String> bridgeCommand(String launch) {
        var words = NativeMcpProcess.launchWords(launch);
        if (words.isEmpty()) return List.of();
        String executable = words.getFirst();
        int flags = 1;
        if (NativeMcpProcess.executable(executable, "npx")) {
            if (flags < words.size() && List.of("-y", "--yes").contains(words.get(flags))) flags++;
            if (flags == words.size() || !BRIDGE_PACKAGE.matcher(words.get(flags++)).matches()) return List.of();
        } else if (!NativeMcpProcess.executable(executable, "claude-agent-acp")) {
            return List.of();
        }
        return words.subList(flags, words.size()).stream().allMatch("--hide-claude-auth"::equals) ? words : List.of();
    }
}

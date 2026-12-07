package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class CodexMcpDiagnostics implements AgentMcpProbe {
    private static final Pattern PACKAGE = Pattern.compile("@agentclientprotocol/codex-acp(?:@[\\w.-]+)?");
    private final ObjectMapper json;

    public CodexMcpDiagnostics(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(String agent) {
        return "codex".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        var command = new ArrayList<>(NativeMcpProcess.launchWords(request.launchCommand()));
        boolean installed = command.size() == 1 && NativeMcpProcess.executable(command.getFirst(), "codex-acp");
        boolean npm = command.size() >= 2 && NativeMcpProcess.executable(command.getFirst(), "npx")
                && PACKAGE.matcher(command.getLast()).matches()
                && command.subList(1, command.size() - 1).stream().allMatch(List.of("-y", "--yes", "--offline")::contains);
        if (!installed && !npm) {
            return McpDiagnosticResult.failure("UNSUPPORTED", "Cannot locate the Codex app-server for the configured launch command");
        }
        // The bridge's cli subcommand uses its bundled Codex, including the native CODEX_PATH override.
        command.addAll(List.of("cli", "app-server"));
        command.addAll(request.cliArgs());
        Process process = request.start(command, Map.of());
        try (var responses = NativeMcpProcess.stdout(process)) {
            var stdin = process.getOutputStream();
            write(stdin, Map.of("method", "initialize", "id", 1, "params", Map.of(
                    "clientInfo", Map.of("name", "hgsdlc", "version", "1"), "capabilities", Map.of("experimentalApi", true))));
            var init = reply(responses, 1, request);
            if (init.hasNonNull("error")) return rpcError(request, init);
            if (!init.path("result").isObject()) throw new IOException("Invalid Codex initialization response");
            write(stdin, Map.of("method", "initialized"));
            var params = json.createObjectNode().put("cwd", request.workspace().toString()).put("detail", "toolsAndAuthOnly");
            var cursors = new HashSet<String>();
            for (int id = 2; ; id++) {
                write(stdin, Map.of("method", "mcpServerStatus/list", "id", id, "params", params));
                var response = reply(responses, id, request);
                if (response.hasNonNull("error")) return rpcError(request, response);
                var result = response.path("result");
                if (!result.path("data").isArray()) throw new IOException("Invalid Codex MCP server list");
                for (var row : result.path("data")) {
                    if (request.serverName().equals(row.path("name").textValue())) {
                        request.recordOutput(row);
                        if (row.hasNonNull("toolsError")) {
                            return McpDiagnosticResult.failure("AGENT_STATUS", row.path("toolsError").asText("MCP discovery failed"));
                        }
                        var tools = row.path("tools");
                        if (!tools.isObject() || (tools.isEmpty() && !row.has("toolsError") && !row.path("serverInfo").isObject())) {
                            return McpDiagnosticResult.failure("UNSUPPORTED", "This Codex version did not confirm tool discovery");
                        }
                        return McpDiagnosticResult.success(tools.size());
                    }
                }
                String cursor = result.path("nextCursor").textValue();
                if (cursor == null || cursor.isBlank()) return McpDiagnosticResult.failure("AGENT_STATUS", "Codex did not report this MCP server");
                if (!cursors.add(cursor)) throw new IOException("Codex repeated the MCP status cursor");
                params.put("cursor", cursor);
            }
        }
    }

    private McpDiagnosticResult rpcError(Request request, JsonNode response) {
        request.recordOutput(response);
        JsonNode error = response.path("error");
        if (error.path("code").asInt() == -32601) {
            return McpDiagnosticResult.failure("UNSUPPORTED", "This Codex app-server does not support MCP status.");
        }
        return McpDiagnosticResult.failure("AGENT_STATUS", error.path("message").asText("Codex app-server request failed"));
    }

    private JsonNode reply(BufferedReader reader, int id, Request request) throws Exception {
        while (true) {
            request.remaining();
            var response = json.readTree(NativeMcpProcess.readLine(reader, 4 * 1024 * 1024));
            if (response != null && response.path("id").asInt(-1) == id && !response.has("method")) return response;
        }
    }

    private void write(OutputStream stdin, Map<String, ?> message) throws IOException {
        stdin.write((json.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
    }
}

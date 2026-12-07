package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class OpenCodeMcpDiagnostics implements AgentMcpProbe {
    private static final int RESPONSE_LIMIT = 256 * 1024;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    public OpenCodeMcpDiagnostics(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(String agent) {
        return "opencode".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        var command = new ArrayList<>(NativeMcpProcess.launchWords(request.launchCommand()));
        if (command.isEmpty() || !NativeMcpProcess.executable(command.getFirst(), "opencode")
                || !command.remove("acp") || !supportsGlobalFlags(command)) {
            return McpDiagnosticResult.failure("UNSUPPORTED", "Cannot locate the OpenCode server for the configured launch command");
        }
        command.add(1, "serve");
        command.addAll(List.of("--stdio", "--hostname", "127.0.0.1", "--port", "0"));
        command.addAll(request.cliArgs());
        String password = UUID.randomUUID().toString();
        Process process = request.start(command, isolatedEnvironment(request, password));
        try (var stdout = NativeMcpProcess.stdout(process)) {
            String address = json.readTree(NativeMcpProcess.readLine(stdout, 4096)).path("url").asText("");
            if (!address.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}")) {
                throw new IOException("OpenCode did not report a private loopback endpoint");
            }
            URI endpoint = URI.create(address + "/api/mcp?directory=" +
                    URLEncoder.encode(request.workspace().toString(), StandardCharsets.UTF_8));
            String auth = Base64.getEncoder().encodeToString(("opencode:" + password).getBytes(StandardCharsets.UTF_8));
            // An empty list while the workspace loads is normal. Poll this same server until discovery finishes.
            while (process.isAlive()) {
                var query = HttpRequest.newBuilder(endpoint).timeout(request.remaining()).header("Authorization", "Basic " + auth).build();
                var response = http.send(query, HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    if (response.statusCode() != 200) {
                        String stage = response.statusCode() == 404 ? "UNSUPPORTED" : "AGENT_STATUS";
                        return McpDiagnosticResult.failure(stage, "OpenCode MCP status returned HTTP " + response.statusCode());
                    }
                    byte[] bytes = body.readNBytes(RESPONSE_LIMIT + 1);
                    if (bytes.length > RESPONSE_LIMIT) throw new IOException("OpenCode MCP status exceeded the size limit");
                    JsonNode rows = json.readTree(bytes).path("data");
                    if (!rows.isArray()) return McpDiagnosticResult.failure("UNSUPPORTED", "Invalid OpenCode MCP status response");
                    for (var row : rows) {
                        if (request.serverName().equals(row.path("name").textValue())) {
                            request.recordOutput(row);
                            var status = row.path("status");
                            String state = status.path("status").asText();
                            if ("connected".equals(state)) return McpDiagnosticResult.connected();
                            if ("needs_auth".equals(state) && !request.administrator()) return McpDiagnosticResult.failure("UNSUPPORTED",
                                    "OpenCode requires authentication in this isolated check. Saved OAuth credentials from Run are unavailable here.");
                            if (!"pending".equals(state)) return McpDiagnosticResult.failure("AGENT_STATUS",
                                    status.path("error").asText("OpenCode reported MCP status " + state));
                        }
                    }
                }
                Thread.sleep(Math.min(100, request.remaining().toMillis()));
            }
            throw new IOException("OpenCode exited before reporting MCP status");
        }
    }

    private boolean supportsGlobalFlags(List<String> command) {
        for (int i = 1; i < command.size(); i++) {
            String arg = command.get(i);
            if ("--print-logs".equals(arg) || arg.startsWith("--log-level=")) continue;
            if (!"--log-level".equals(arg) || ++i >= command.size() || command.get(i).startsWith("-")) return false;
        }
        return true;
    }

    private Map<String, String> isolatedEnvironment(Request request, String password) throws IOException {
        Path workspace = request.workspace();
        Path home = Files.createTempDirectory(workspace, ".opencode-diagnostic-");
        var env = new HashMap<String, String>();
        env.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        // An administrator can use the same OAuth login as Run. Project drafts use their explicit credentials.
        if (!request.administrator()) env.put("XDG_DATA_HOME", home.resolve("data").toString());
        env.put("XDG_CACHE_HOME", home.resolve("cache").toString());
        env.put("XDG_STATE_HOME", home.resolve("state").toString());
        env.put("XDG_RUNTIME_DIR", home.toString());
        env.put("OPENCODE_CONFIG_DIR", home.resolve("config/opencode").toString());
        env.put("OPENCODE_CONFIG", workspace.resolve("opencode.json").toString());
        env.put("OPENCODE_CONFIG_CONTENT", "{}");
        env.put("OPENCODE_SERVER_USERNAME", "opencode");
        env.put("OPENCODE_SERVER_PASSWORD", password);
        return env;
    }
}

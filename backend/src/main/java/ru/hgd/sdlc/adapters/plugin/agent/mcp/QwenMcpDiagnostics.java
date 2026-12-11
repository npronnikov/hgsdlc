package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

@Component
public class QwenMcpDiagnostics implements AgentMcpProbe {
    private static final String STATUS = "qwen/status/workspace/mcp";
    private static final Set<String> PROVIDER_KEYS = Set.of("OPENAI_API_KEY", "ANTHROPIC_API_KEY",
            "GEMINI_API_KEY", "GOOGLE_API_KEY", "DASHSCOPE_API_KEY", "QWEN_API_KEY");

    private final ObjectMapper json;

    public QwenMcpDiagnostics(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(String agent) {
        return "qwen".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        return diagnoseWorkspace(request, isolatedEnvironment(request), json);
    }

    static McpDiagnosticResult diagnoseWorkspace(Request request, Map<String, String> environment,
                                                 ObjectMapper json) throws Exception {
        boolean giga = "gigacode".equals(request.agent());
        String agent = giga ? "GigaCode" : "Qwen";
        var started = request.startAcp(environment);
        try {
            var connection = started.connection();
            // GigaCode exposes status after initialize. session/new would require a model login.
            if (!giga) {
                connection.newSession(request.workspace(), request.remaining());
            }
            return inspect(request, connection);
        } catch (AcpRuntimeException ex) {
            var code = ex.getDetails().get("agent_error_code");
            if (code != null) {
                request.recordOutput(json.valueToTree(ex.getDetails()));
            }
            if (Integer.valueOf(-32601).equals(code)) {
                return McpDiagnosticResult.failure("UNSUPPORTED", giga
                        ? "The configured GigaCode CLI does not support the requested workspace MCP operation."
                        : "The configured Qwen CLI lacks the MCP status extension. Use Qwen Code 0.26.4 or newer.");
            }
            if ("ACP_TIMEOUT".equals(ex.getErrorCode())) {
                return McpDiagnosticResult.failure("TIMEOUT", agent + " did not respond before the MCP check timed out.");
            }
            if (code == null) request.recordProcessFailure(started.process(), started.connection().takeStderrTail());
            return McpDiagnosticResult.failure("AGENT_STATUS", agent + " could not complete the MCP check.");
        } finally {
            request.stopAcp(started);
        }
    }

    // Qwen-compatible agents expose these extensions through the same ACP namespace.
    private static McpDiagnosticResult inspect(Request request, AcpClientSideConnection connection)
            throws InterruptedException, TimeoutException, IOException {
        var target = Map.of("cwd", request.workspace().toString(), "serverName", request.serverName());
        String agent = "gigacode".equals(request.agent()) ? "GigaCode" : "Qwen";
        boolean restarted = false;
        boolean approvalRequested = false;
        while (true) {
            var response = connection.extension(STATUS, Map.of("cwd", request.workspace().toString()), request.remaining());
            JsonNode server = findServer(response, request.serverName());
            if (server == null) {
                if (response != null) request.recordOutput(response);
                return McpDiagnosticResult.failure("AGENT_STATUS", agent + " did not report the configured MCP server.");
            }
            request.recordOutput(server);
            if (server.hasNonNull("configOrigin") && !"workspace_settings".equals(server.path("configOrigin").textValue())) {
                return McpDiagnosticResult.failure("AGENT_STATUS", agent + " loaded the server from another configuration.");
            }
            if (server.path("disabled").asBoolean() || server.hasNonNull("disabledReason")) {
                return McpDiagnosticResult.failure("AGENT_STATUS", agent + " disabled the configured MCP server.");
            }
            String approval = server.path("approvalState").asText("");
            if ("gigacode".equals(request.agent()) && "pending".equals(approval)
                    && "workspace_settings".equals(server.path("configOrigin").textValue())) {
                var identity = connection.agentInfo();
                if (identity == null || !"gigacode".equals(identity.path("name").textValue())
                        || !request.workspace().toRealPath().toString().equals(response.path("workspaceCwd").textValue())) {
                    return McpDiagnosticResult.failure("APPROVAL",
                            "GigaCode did not confirm the diagnostic workspace and agent identity required for approval.");
                }
                if (!request.approveForThisCheck()) {
                    return McpDiagnosticResult.approvalRequired("GigaCode project MCP server approval is pending.");
                }
                if (approvalRequested) {
                    return McpDiagnosticResult.failure("APPROVAL", "GigaCode still reports approval as pending.");
                }
                approvalRequested = true;
                var managed = connection.extension("qwen/control/workspace/mcp/manage",
                        Map.of("cwd", request.workspace().toString(), "serverName", request.serverName(),
                                "action", "approve"), request.remaining());
                request.recordOutput(managed);
                if (managed == null || !managed.path("ok").asBoolean()
                        || !request.serverName().equals(managed.path("serverName").textValue())
                        || !"approve".equals(managed.path("action").textValue())) {
                    return McpDiagnosticResult.failure("APPROVAL", "GigaCode did not confirm the requested approval.");
                }
                continue;
            }
            if (!approval.isEmpty() && !"approved".equals(approval)) {
                return McpDiagnosticResult.failure("APPROVAL", switch (approval) {
                    case "pending" -> agent + " project MCP server approval is pending.";
                    case "rejected" -> agent + " project MCP server approval was rejected.";
                    default -> agent + " did not grant approval for the project MCP server.";
                });
            }
            if (server.path("requiresAuth").asBoolean()) {
                return McpDiagnosticResult.failure("AGENT_STATUS", agent + " reports that the MCP server requires authentication.");
            }
            switch (server.path("mcpStatus").asText()) {
                case "connected" -> {
                    var inventory = connection.extension(STATUS + "/tools", target, request.remaining());
                    if (inventory != null) request.recordOutput(inventory);
                    if (inventory == null || !inventory.path("initialized").asBoolean()
                            || !inventory.path("acpChannelLive").asBoolean() || !inventory.path("tools").isArray()
                            || !request.serverName().equals(inventory.path("serverName").textValue())
                            || !inventory.path("errors").isEmpty()) {
                        return McpDiagnosticResult.failure("AGENT_STATUS", agent + " did not report a live tool inventory.");
                    }
                    return McpDiagnosticResult.success(inventory.path("tools").size());
                }
                case "connecting" -> Thread.sleep(Math.min(100, request.remaining().toMillis()));
                case "disconnected" -> {
                    if (restarted) {
                        return McpDiagnosticResult.failure("AGENT_STATUS", agent + " reports the MCP server is disconnected.");
                    }
                    connection.extension("qwen/control/workspace/mcp/restart", target, request.remaining());
                    restarted = true;
                }
                default -> {
                    return McpDiagnosticResult.failure("AGENT_STATUS", agent + " returned an unknown MCP connection state.");
                }
            }
        }
    }

    private static JsonNode findServer(JsonNode response, String name) {
        if (response == null || !response.path("initialized").asBoolean() || !response.path("servers").isArray()) {
            return null;
        }
        for (var server : response.path("servers")) {
            if (name.equals(server.path("name").textValue())) return server;
        }
        return null;
    }

    private Map<String, String> isolatedEnvironment(Request request) throws IOException, InterruptedException, TimeoutException {
        var environment = new HashMap<>(request.environment());
        var paths = McpDiagnosticShell.settingsPathEnvironment(request);
        String configuredHome = paths.get("QWEN_HOME");
        Path originalHome = request.workspace().resolve(configuredHome == null || configuredHome.isBlank()
                ? Path.of(paths.getOrDefault("HOME", System.getProperty("user.home")), ".qwen")
                : Path.of(configuredHome));
        Path userHome = Files.createTempDirectory(request.workspace(), ".qwen-diagnostic-");
        Path home = Files.createDirectory(userHome.resolve(".qwen"));
        Path sourceSettings = originalHome.resolve("settings.json");
        if (Files.isRegularFile(sourceSettings)) {
            JsonNode settings = json.readerFor(JsonNode.class).with(JsonReadFeature.ALLOW_JAVA_COMMENTS)
                    .readValue(sourceSettings.toFile());
            if (settings != null && settings.isObject()) {
                var isolated = json.createObjectNode();
                if (settings.path("security").has("auth")) {
                    isolated.putObject("security").set("auth", settings.path("security").path("auth"));
                }
                for (String field : Set.of("model", "modelProviders")) {
                    if (settings.has(field)) isolated.set(field, settings.get(field));
                }
                var providerEnvironment = isolated.putObject("env");
                for (String key : PROVIDER_KEYS) copyEnv(settings, key, providerEnvironment);
                for (var group : settings.path("modelProviders")) {
                    for (var provider : group) {
                        copyEnv(settings, provider.path("envKey").asText(""), providerEnvironment);
                    }
                }
                json.writeValue(home.resolve("settings.json").toFile(), isolated);
            }
        }
        Path credentials = originalHome.resolve("oauth_creds.json");
        if (Files.isRegularFile(credentials)) Files.copy(credentials, home.resolve("oauth_creds.json"));
        environment.put("HOME", userHome.toString());
        environment.put("QWEN_HOME", home.toString());
        environment.put("QWEN_RUNTIME_DIR", home.toString());
        return environment;
    }

    private void copyEnv(JsonNode settings, String key, ObjectNode target) {
        if (settings.path("env").has(key)) target.set(key, settings.path("env").get(key));
    }
}

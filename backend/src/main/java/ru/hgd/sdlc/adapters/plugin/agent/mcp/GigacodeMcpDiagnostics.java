package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class GigacodeMcpDiagnostics implements AgentMcpProbe {
    private final ObjectMapper json;

    public GigacodeMcpDiagnostics(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(String agent) {
        return "gigacode".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        return QwenMcpDiagnostics.diagnoseWorkspace(request, isolatedEnvironment(request), json);
    }

    private Map<String, String> isolatedEnvironment(Request request) throws IOException {
        var environment = new HashMap<>(request.environment());
        String userHome = environment.getOrDefault("HOME", System.getenv().getOrDefault("HOME", System.getProperty("user.home")));
        String fallback = Path.of(userHome, ".gigacode").toString();
        String qwenHome = environment.getOrDefault("QWEN_HOME", System.getenv("QWEN_HOME"));
        String gigaHome = environment.getOrDefault("GIGACODE_HOME", System.getenv("GIGACODE_HOME"));
        Path original = request.workspace().resolve(gigaHome != null && !gigaHome.isBlank() ? gigaHome
                : qwenHome != null && !qwenHome.isBlank() ? qwenHome : fallback);
        Path isolated = Files.createTempDirectory(request.workspace(), ".gigacode-diagnostic-");
        Path settingsFile = original.resolve("settings.json");
        if (Files.isRegularFile(settingsFile)) {
            JsonNode source = json.readerFor(JsonNode.class).with(JsonReadFeature.ALLOW_JAVA_COMMENTS)
                    .readValue(settingsFile.toFile());
            var settings = json.createObjectNode();
            for (String section : List.of("security", "model", "modelProviders", "env", "mcp")) {
                if (source != null && source.has(section)) settings.set(section, source.get(section));
            }
            json.writeValue(isolated.resolve("settings.json").toFile(), settings);
        }
        // GigaCode 26.11 stores file-backed MCP and provider credentials in .protected-storage.
        // Earlier releases kept the same files at the root of GIGACODE_HOME.
        for (String directory : List.of("", ".protected-storage")) {
            for (String name : List.of("gigacode_token.json", "mcp-secrets-v1.json", "mcp-oauth-tokens.json",
                    "mcp-oauth-tokens-v2.json", "oauth_creds.json")) {
                Path source = original.resolve(directory).resolve(name);
                if (Files.isRegularFile(source)) {
                    Path targetDirectory = isolated.resolve(directory);
                    Files.createDirectories(targetDirectory);
                    var permissions = Files.getFileAttributeView(targetDirectory, PosixFileAttributeView.class);
                    if (permissions != null) permissions.setPermissions(PosixFilePermissions.fromString("rwx------"));
                    Files.copy(source, targetDirectory.resolve(name));
                }
            }
        }
        environment.put("QWEN_CODE_MCP_APPROVALS_PATH", snapshotApprovals(request, original, isolated).toString());
        environment.put("GIGACODE_HOME", isolated.toString());
        environment.put("QWEN_HOME", isolated.toString());
        environment.put("GIGACODE_RUNTIME_DIR", isolated.toString());
        environment.put("QWEN_RUNTIME_DIR", isolated.toString());
        return environment;
    }

    // The vendor keys decisions by workspace and server and checks the configuration hash on read.
    // Writing new approvals into this snapshot keeps the operator's store untouched.
    private Path snapshotApprovals(Request request, Path original, Path isolated) throws IOException {
        String override = request.environment().getOrDefault("QWEN_CODE_MCP_APPROVALS_PATH",
                System.getenv("QWEN_CODE_MCP_APPROVALS_PATH"));
        Path approvals = override == null || override.isBlank() ? original.resolve("mcpApprovals.json")
                : request.workspace().resolve(override);
        Path snapshot = isolated.resolve("mcpApprovals.json");
        if (!Files.isRegularFile(approvals)) return snapshot;
        JsonNode source = json.readerFor(JsonNode.class).with(JsonReadFeature.ALLOW_JAVA_COMMENTS)
                .readValue(approvals.toFile());
        String workspace = request.workspace().toRealPath().toString();
        var selected = json.createObjectNode();
        if (source != null) {
            source.fields().forEachRemaining(entry -> {
                // GigaCode merges case variants of absolute project keys on Windows.
                boolean matches = java.io.File.separatorChar == '\\'
                        ? workspace.equalsIgnoreCase(entry.getKey()) : workspace.equals(entry.getKey());
                JsonNode decision = entry.getValue().get(request.serverName());
                if (matches && decision != null) selected.putObject(entry.getKey()).set(request.serverName(), decision);
            });
        }
        json.writeValue(snapshot.toFile(), selected);
        return snapshot;
    }
}

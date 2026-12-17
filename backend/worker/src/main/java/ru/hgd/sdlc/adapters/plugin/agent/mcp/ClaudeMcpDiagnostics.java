package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class ClaudeMcpDiagnostics implements AgentMcpProbe {
    private static final Set<String> ACP_FIELDS = Set.of("type", "command", "args", "cwd", "url", "auth", "description");
    private final ObjectMapper json;

    @Override
    public boolean supports(String agent) {
        return "claude".equals(agent);
    }

    @Override
    public McpDiagnosticResult diagnose(Request request) throws Exception {
        var connection = request.setting().config().path("connection");
        var fields = connection.fieldNames();
        while (fields.hasNext()) {
            if (!ACP_FIELDS.contains(fields.next())) {
                return McpDiagnosticResult.failure("UNSUPPORTED", "UNSUPPORTED_CLAUDE_OPTIONS");
            }
        }
        // ACP has no per-server cwd. The service only allows an explicit project root here.
        var cwd = connection.hasNonNull("cwd")
                ? request.workspace().resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG) : request.workspace();
        var server = sessionServer(request);
        var home = Files.createTempDirectory(request.workspace(), ".claude-diagnostic-");
        return AcpMcpSession.check(json, request, cwd, List.of(server), Map.of(
                "CLAUDE_CONFIG_DIR", home.toString(), "CLAUDE_SECURESTORAGE_CONFIG_DIR", home.toString(),
                "XDG_CACHE_HOME", home.resolve("cache").toString(), "CLAUDE_CODE_TMPDIR", home.resolve("tmp").toString()));
    }

    private Map<String, ?> sessionServer(Request request) throws IOException {
        var config = request.setting().config();
        var connection = config.path("connection");
        String name = request.serverName();
        boolean http = request.setting().transport() == McpTransport.HTTP;
        var entries = new ArrayList<Map<String, String>>();
        var auth = connection.path("auth");
        if (http && "BEARER".equals(auth.path("type").asText())) {
            var token = auth.path("token");
            String bearer = value(request, token, McpEnvironmentNameUtil.bearerTokenName(token, name));
            entries.add(Map.of("name", "Authorization", "value", "Bearer " + bearer));
        }
        for (var entry : config.path(http ? "headers" : "environment")) {
            String key = entry.path("name").asText();
            var value = entry.path("value");
            String env = http ? McpEnvironmentNameUtil.headerSecretName(value, name, key) : key;
            entries.add(Map.of("name", key, "value", value(request, value, env)));
        }
        if (http) return Map.of("name", name, "type", "http", "url", connection.path("url").asText(), "headers", entries);
        return Map.of("name", name, "command", connection.path("command").asText(),
                "args", connection.hasNonNull("args") ? connection.get("args") : List.of(), "env", entries);
    }

    private String value(Request request, JsonNode value, String env) throws IOException {
        if ("PLAIN".equals(value.path("kind").asText())) return value.path("value").asText();
        String secret = request.environment().get(env);
        if (secret == null) throw new IOException("Missing MCP credential");
        return secret;
    }
}

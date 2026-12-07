package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class OpenCodeDiagnosticConfig {
    static RenderedMcpConfig render(ObjectMapper objectMapper, AgentMcpConfigRenderer.RenderRequest request) {
        Path configPath = Path.of("opencode.json");
        Path file = request.configRoot().resolve(configPath);
        ObjectNode config;
        ObjectNode servers;
        try {
            config = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    ? objectMapper.readValue(file.toFile(), ObjectNode.class) : objectMapper.createObjectNode();
            if (config == null) throw new ValidationException("Invalid OpenCode settings");
            servers = config.withObject("/mcp").putObject("servers");
        } catch (IOException | UnsupportedOperationException ex) {
            throw new ValidationException("Invalid OpenCode settings");
        }
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting == null) {
                continue;
            }
            JsonNode connection = setting.config().path("connection");
            ObjectNode server = servers.putObject(ref);
            AgentMcpJson.appendCustomConnectionFields(server, connection);
            if (setting.transport() == McpTransport.HTTP) {
                server.put("type", "remote");
                server.put("url", connection.path("url").asText());
                ObjectNode headers = AgentMcpJson.httpHeaders(objectMapper, setting.config(), OpenCodeDiagnosticConfig::envRef);
                if (!headers.isEmpty()) {
                    server.set("headers", headers);
                }
            } else {
                server.put("type", "local");
                var command = server.putArray("command").add(connection.path("command").asText());
                connection.path("args").forEach(command::add);
                if (connection.hasNonNull("cwd")) {
                    server.put("cwd", connection.path("cwd").asText().replace("${PROJECT_ROOT}",
                            LogicalPathUtil.toSlashString(request.projectRoot().toAbsolutePath().normalize())));
                }
                ObjectNode env = AgentMcpJson.stdioEnv(objectMapper, setting);
                setting.config().path("environment").forEach(binding -> {
                    if ("SECRET".equalsIgnoreCase(binding.at("/value/kind").asText())) {
                        String name = binding.path("name").asText();
                        env.put(name, envRef(name));
                    }
                });
                if (!env.isEmpty()) {
                    server.set("environment", env);
                }
            }
        }
        return new RenderedMcpConfig(Map.of(configPath, AgentMcpJson.write(objectMapper, config)), List.of(),
                Map.of("mcp_refs", request.selectedRefs()));
    }

    private static String envRef(String name) {
        return "{env:" + name + "}";
    }
}

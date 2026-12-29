package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiFunction;

@Service
public class McpWorkspaceMaterializer {
    public static final String CODEX_DEFAULTS_TOML = "[features]\nmulti_agent = true\n";

    private final ObjectMapper objectMapper;
    private final McpSecretValueResolver secretValueResolver;

    public McpWorkspaceMaterializer(ObjectMapper objectMapper, McpSecretValueResolver secretValueResolver) {
        this.objectMapper = objectMapper;
        this.secretValueResolver = secretValueResolver;
    }

    public List<AcpMcpServer> materialize(RunEntity run, FlowModel flow, NodeModel node, Path projectRoot, Path workingRoot) {
        String agent = flow == null || flow.getCodingAgent() == null ? "" : flow.getCodingAgent().trim().toLowerCase(Locale.ROOT);
        if (!AcpMcpServer.supports(agent)) return List.of();
        Path root = (workingRoot == null ? projectRoot : workingRoot).toAbsolutePath().normalize();
        var servers = new ArrayList<AcpMcpServer>();
        String json = run == null ? null : run.getMcpSnapshotJson();
        if (json != null && !json.isBlank() && node != null && node.getId() != null) {
            var snapshot = readSnapshot(json);
            var binding = snapshot.nodeBindings().get(node.getId());
            if (binding != null) {
                for (String ref : binding.resolvedRefs()) {
                    servers.add(prepareServer(ref, snapshot.settings().get(ref), projectRoot, root,
                            (key, field) -> resolveSecret(field, ref, key)));
                }
            }
        }
        prepareAgentDefaults(agent, root);
        return List.copyOf(servers);
    }

    private McpRunSnapshot readSnapshot(String json) {
        try {
            var snapshot = objectMapper.readValue(json, McpRunSnapshot.class);
            if (snapshot != null) return snapshot;
        } catch (IOException ignored) {
            // Parsing errors may include fragments of the snapshot.
        }
        throw new ValidationException("Invalid run mcp_snapshot_json");
    }

    public static AcpMcpServer prepareServer(String ref, McpRunSnapshot.Setting setting, Path projectRoot, Path root,
                                             BiFunction<String, JsonNode, String> resolveSecret) {
        if (setting == null || setting.transport() == null || setting.config() == null) {
            throw new ValidationException("Missing MCP configuration for server '" + ref + "'");
        }
        String unsupported = AcpMcpServer.unsupportedOption(setting);
        if (unsupported != null) {
            throw new ValidationException("ACP does not support connection." + unsupported + " for MCP server '" + ref + "'");
        }
        var server = AcpMcpServer.from(ref, setting, resolveSecret);
        if (!(server instanceof AcpMcpServer.Stdio stdio)) return server;
        try {
            return prepareCommand(stdio, setting.config().at("/connection/cwd"), projectRoot, root);
        } catch (InvalidPathException ignored) {
            // InvalidPathException includes the raw input, which can be a resolved PATH secret.
            throw new ValidationException("Invalid path for MCP server '" + ref + "'");
        }
    }

    private static AcpMcpServer.Stdio prepareCommand(AcpMcpServer.Stdio stdio, JsonNode cwd, Path projectRoot, Path root) {
        String ref = stdio.name();
        Path directory = root;
        if (!cwd.isMissingNode() && !cwd.isNull()) {
            Path project = projectRoot.toAbsolutePath().normalize();
            directory = Path.of(cwd.asText().trim().replace("${PROJECT_ROOT}", project.toString())).normalize();
            if (!directory.startsWith(project)) throw new ValidationException("Invalid MCP working directory for '" + ref + "'");
        }
        String command = executable(stdio, directory);
        if (directory.equals(root)) return new AcpMcpServer.Stdio(ref, command, stdio.args(), stdio.env());
        // ACP has one cwd for the whole session. Change only the child's cwd, without shell interpolation.
        var args = new ArrayList<>(List.of("-C", directory.toString(), "--", command));
        args.addAll(stdio.args());
        return new AcpMcpServer.Stdio(ref, "/usr/bin/env", args, stdio.env());
    }

    private static String executable(AcpMcpServer.Stdio stdio, Path cwd) {
        String command = stdio.command();
        if (command.contains("/")) return cwd.resolve(command).normalize().toString();
        String searchPath = stdio.env().stream().filter(entry -> "PATH".equals(entry.name()))
                .map(AcpMcpServer.Entry::value).findFirst().orElseGet(() -> System.getenv().getOrDefault("PATH", ""));
        // Relative and empty PATH entries are relative to the server's own working directory.
        for (String dir : searchPath.split(java.io.File.pathSeparator, -1)) {
            Path path = cwd.resolve(dir).resolve(command);
            if (Files.isRegularFile(path) && Files.isExecutable(path)) return path.normalize().toString();
        }
        throw new ValidationException("Executable not found for MCP server '" + stdio.name() + "'");
    }

    private String resolveSecret(JsonNode value, String ref, String binding) {
        try {
            var secret = secretValueResolver.resolve(UUID.fromString(value.path("secret_id").asText("")));
            if (secret.isPresent()) return secret.get();
        } catch (IllegalArgumentException ignored) {
            // Report the field, never its value or its storage identifier.
        }
        throw new ValidationException("MCP secret is unavailable for server '" + ref + "', binding '" + binding + "'");
    }

    private void prepareAgentDefaults(String agent, Path root) {
        try {
            if ("claude".equals(agent)) return;
            boolean codex = "codex".equals(agent);
            Path file = codex ? root.resolve(".codex-home/config.toml") : root.resolve("." + agent + "/settings.json");
            if (Files.isSymbolicLink(file.getParent()) || Files.isSymbolicLink(file)) {
                throw new ValidationException("Agent settings path must not be a symlink");
            }
            if (codex) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, CODEX_DEFAULTS_TOML);
            } else if (Files.exists(file)) {
                // A resumed Run can still have settings written by an older worker.
                String original = Files.readString(file);
                String cleaned = withoutWorkspaceServers(objectMapper, original);
                if (!cleaned.equals(original)) Files.writeString(file, cleaned);
            }
        } catch (IOException ex) {
            throw new ValidationException("Failed to prepare agent settings for " + agent);
        }
    }

    public static String withoutWorkspaceServers(ObjectMapper mapper, String json) {
        try {
            if (mapper.readTree(json) instanceof ObjectNode settings) {
                if (!settings.has("mcpServers") && !settings.has("mcp")) return json;
                settings.remove(List.of("mcpServers", "mcp"));
                return mapper.writeValueAsString(settings);
            }
        } catch (IOException ignored) {
            // Do not surface the contents of the settings file.
        }
        throw new ValidationException("Invalid agent settings");
    }
}

package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class McpWorkspaceMaterializer {
    private final ObjectMapper objectMapper;
    private final Map<String, AgentMcpConfigRenderer> renderersByAgent;

    public McpWorkspaceMaterializer(ObjectMapper objectMapper, List<AgentMcpConfigRenderer> renderers) {
        this.objectMapper = objectMapper;
        this.renderersByAgent = (renderers == null ? List.<AgentMcpConfigRenderer>of() : renderers).stream()
                .collect(java.util.stream.Collectors.toMap(
                        renderer -> rendererKey(renderer),
                        renderer -> renderer,
                        (left, right) -> left
                ));
    }

    public RenderedMcpConfig materialize(RunEntity run, FlowModel flowModel, NodeModel node, Path projectRoot, Path configRoot) {
        String codingAgent = normalize(flowModel == null ? null : flowModel.getCodingAgent());
        AgentMcpConfigRenderer renderer = renderersByAgent.get(codingAgent);
        if (renderer == null) {
            return new RenderedMcpConfig(Map.of(), List.of(), Map.of("mcp_refs", List.of()));
        }
        Path targetRoot = configRoot == null ? projectRoot : configRoot;
        McpRunSnapshot snapshot = readSnapshot(run == null ? null : run.getMcpSnapshotJson());
        McpRunSnapshot.NodeBinding binding = snapshot.nodeBindings().get(node == null ? null : node.getId());
        List<String> selectedRefs = binding == null ? List.of() : binding.resolvedRefs();
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                codingAgent,
                projectRoot,
                targetRoot,
                snapshot.settings(),
                selectedRefs
        ));
        writeFiles(targetRoot, rendered);
        return new RenderedMcpConfig(
                rendered.filesToWrite(),
                rendered.additionalCliArgs(),
                resolveEnvironment(run, snapshot, selectedRefs),
                fingerprint(rendered),
                rendered.auditMetadata()
        );
    }

    private McpRunSnapshot readSnapshot(String json) {
        if (json == null || json.isBlank()) {
            return new McpRunSnapshot(1, null, Map.of(), Map.of(), List.of());
        }
        try {
            return objectMapper.readValue(json, McpRunSnapshot.class);
        } catch (IOException ex) {
            throw new ValidationException("Invalid run mcp_snapshot_json");
        }
    }

    private void writeFiles(Path configRoot, RenderedMcpConfig rendered) {
        for (Map.Entry<Path, String> entry : rendered.filesToWrite().entrySet()) {
            Path normalizedRoot = configRoot.toAbsolutePath().normalize();
            Path path = normalizedRoot.resolve(entry.getKey()).normalize();
            if (!path.startsWith(normalizedRoot)) {
                throw new ValidationException("MCP config path escapes config root");
            }
            try {
                Path parent = path.getParent();
                Files.createDirectories(parent);
                if (Files.isSymbolicLink(parent) || Files.isSymbolicLink(path)) {
                    throw new ValidationException("MCP config path must not be a symlink");
                }
                Path realParent = parent.toRealPath(LinkOption.NOFOLLOW_LINKS);
                Path realRoot = normalizedRoot.toRealPath(LinkOption.NOFOLLOW_LINKS);
                if (!realParent.startsWith(realRoot)) {
                    throw new ValidationException("MCP config path escapes config root");
                }
                String content = mergeExistingSettingsIfNeeded(path, entry);
                Files.writeString(path, content, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new ValidationException("Failed to write MCP config: " + entry.getKey());
            }
        }
    }

    private String mergeExistingSettingsIfNeeded(Path path, Map.Entry<Path, String> entry) throws IOException {
        String relativePath = entry.getKey().toString();
        if (!relativePath.equals(".qwen/settings.json") && !relativePath.equals(".gigacode/settings.json")) {
            return entry.getValue();
        }
        if (!Files.exists(path)) {
            return entry.getValue();
        }
        ObjectNode existing = objectMapper.readTree(path.toFile()).deepCopy();
        ObjectNode rendered = objectMapper.readTree(entry.getValue()).deepCopy();
        if (rendered.has("mcpServers")) {
            existing.set("mcpServers", rendered.get("mcpServers"));
        }
        if (rendered.has("mcp")) {
            existing.set("mcp", rendered.get("mcp"));
        }
        return objectMapper.writeValueAsString(existing);
    }

    private Map<String, String> resolveEnvironment(RunEntity run, McpRunSnapshot snapshot, List<String> selectedRefs) {
        Map<String, String> launchEnv = readLaunchEnvironment(run == null ? null : run.getEnvironmentJson());
        Map<String, String> result = new LinkedHashMap<>();
        for (String ref : selectedRefs) {
            McpRunSnapshot.Setting setting = snapshot.settings().get(ref);
            if (setting == null) {
                continue;
            }
            for (String name : setting.requiredEnv()) {
                String value = launchEnv.get(name);
                if (value != null) {
                    result.put(name, value);
                }
            }
        }
        return result;
    }

    private Map<String, String> readLaunchEnvironment(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (!(parsed instanceof Map<?, ?> map)) {
                return Map.of();
            }
            Map<String, String> result = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null && value != null) {
                    result.put(String.valueOf(key), String.valueOf(value));
                }
            });
            return result;
        } catch (IOException ex) {
            return Map.of();
        }
    }

    private String fingerprint(RenderedMcpConfig rendered) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            rendered.filesToWrite().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        digest.update(entry.getKey().toString().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) 0);
                        digest.update(entry.getValue().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) 0);
                    });
            for (String arg : rendered.additionalCliArgs()) {
                digest.update(arg.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (Exception ex) {
            throw new ValidationException("Failed to fingerprint MCP config");
        }
    }

    private String rendererKey(AgentMcpConfigRenderer renderer) {
        for (String candidate : List.of("claude", "qwen", "gigacode", "codex")) {
            if (renderer.supportsAgent(candidate)) {
                return candidate;
            }
        }
        return renderer.getClass().getName();
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }
}

package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class McpWorkspaceMaterializer {
    private final ObjectMapper objectMapper;
    private final Map<String, AgentMcpConfigRenderer> renderersByAgent;
    private final McpSecretValueResolver secretValueResolver;

    @Autowired
    public McpWorkspaceMaterializer(
            ObjectMapper objectMapper,
            List<AgentMcpConfigRenderer> renderers,
            McpServerSecretRepository secretRepository
    ) {
        this(objectMapper, renderers, secretId -> secretRepository.findById(secretId).map(secret -> secret.getSecretValue()));
    }

    public McpWorkspaceMaterializer(ObjectMapper objectMapper, List<AgentMcpConfigRenderer> renderers) {
        this(objectMapper, renderers, secretId -> Optional.empty());
    }

    public McpWorkspaceMaterializer(
            ObjectMapper objectMapper,
            List<AgentMcpConfigRenderer> renderers,
            McpSecretValueResolver secretValueResolver
    ) {
        this.objectMapper = objectMapper;
        this.renderersByAgent = (renderers == null ? List.<AgentMcpConfigRenderer>of() : renderers).stream()
                .collect(java.util.stream.Collectors.toMap(
                        renderer -> rendererKey(renderer),
                        renderer -> renderer,
                        (left, right) -> left
                ));
        this.secretValueResolver = secretValueResolver == null ? secretId -> Optional.empty() : secretValueResolver;
    }

    public RenderedMcpConfig materialize(RunEntity run, FlowModel flowModel, NodeModel node, Path projectRoot, Path configRoot) {
        String codingAgent = normalize(flowModel == null ? null : flowModel.getCodingAgent());
        if (!renderersByAgent.containsKey(codingAgent)) {
            return new RenderedMcpConfig(Map.of(), List.of(), Map.of("mcp_refs", List.of()));
        }
        Path targetRoot = configRoot == null ? projectRoot : configRoot;
        McpRunSnapshot snapshot = readSnapshot(run == null ? null : run.getMcpSnapshotJson());
        McpRunSnapshot.NodeBinding binding = snapshot.nodeBindings().get(node == null ? null : node.getId());
        List<String> selectedRefs = binding == null ? List.of() : binding.resolvedRefs();
        Map<String, String> environment = resolveEnvironment(snapshot, selectedRefs);
        RenderedMcpConfig rendered = materialize(new AgentMcpConfigRenderer.RenderRequest(
                codingAgent,
                projectRoot,
                targetRoot,
                snapshot.settings(),
                selectedRefs
        ));
        return new RenderedMcpConfig(
                rendered.filesToWrite(),
                rendered.additionalCliArgs(),
                environment,
                fingerprint(rendered),
                rendered.auditMetadata()
        );
    }

    public RenderedMcpConfig materialize(AgentMcpConfigRenderer.RenderRequest request) {
        var renderer = renderersByAgent.get(request.codingAgent());
        if (renderer == null) throw new ValidationException("Unsupported MCP agent");
        var rendered = renderer.render(request);
        writeFiles(request.configRoot(), rendered);
        return rendered;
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
        String relativePath = LogicalPathUtil.toSlashString(entry.getKey());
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

    private Map<String, String> resolveEnvironment(McpRunSnapshot snapshot, List<String> selectedRefs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String ref : selectedRefs) {
            McpRunSnapshot.Setting setting = snapshot.settings().get(ref);
            if (setting == null) {
                continue;
            }
            for (var binding : McpSecretBinding.from(ref, setting.config())) {
                result.put(binding.environmentName(), resolveSecret(binding.secretId(), ref, binding.key()));
            }
        }
        return result;
    }

    private String resolveSecret(String secretId, String ref, String binding) {
        try {
            UUID parsedSecretId = UUID.fromString(secretId);
            return secretValueResolver.resolve(parsedSecretId)
                    .orElseThrow(() -> unavailableSecret(ref, binding));
        } catch (IllegalArgumentException ex) {
            throw unavailableSecret(ref, binding);
        }
    }

    private ValidationException unavailableSecret(String ref, String binding) {
        return new ValidationException(
                "MCP secret is unavailable for server '" + ref + "', binding '" + binding + "'"
        );
    }

    private String fingerprint(RenderedMcpConfig rendered) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            rendered.filesToWrite().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        digest.update(LogicalPathUtil.toSlashString(entry.getKey()).getBytes(StandardCharsets.UTF_8));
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

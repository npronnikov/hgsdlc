package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.McpFormat;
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
    private final Map<McpFormat, AgentMcpConfigRenderer> renderersByFormat;
    private final AgentTemplateLoader agents;
    private final McpSecretValueResolver secretValueResolver;

    @Autowired
    public McpWorkspaceMaterializer(
            ObjectMapper objectMapper,
            List<AgentMcpConfigRenderer> renderers,
            McpServerSecretRepository secretRepository,
            AgentTemplateLoader agents
    ) {
        this(objectMapper, renderers, secretId -> secretRepository.findById(secretId).map(secret -> secret.getSecretValue()), agents);
    }

    public McpWorkspaceMaterializer(ObjectMapper objectMapper, List<AgentMcpConfigRenderer> renderers, AgentTemplateLoader agents) {
        this(objectMapper, renderers, secretId -> Optional.empty(), agents);
    }

    public McpWorkspaceMaterializer(
            ObjectMapper objectMapper,
            List<AgentMcpConfigRenderer> renderers,
            McpSecretValueResolver secretValueResolver,
            AgentTemplateLoader agents
    ) {
        this.objectMapper = objectMapper;
        this.agents = agents;
        this.renderersByFormat = (renderers == null ? List.<AgentMcpConfigRenderer>of() : renderers).stream()
                .collect(java.util.stream.Collectors.toMap(
                        AgentMcpConfigRenderer::format,
                        renderer -> renderer,
                        (left, right) -> left
                ));
        this.secretValueResolver = secretValueResolver == null ? secretId -> Optional.empty() : secretValueResolver;
    }

    public RenderedMcpConfig materialize(RunEntity run, FlowModel flowModel, NodeModel node, Path projectRoot, Path configRoot) {
        String codingAgent = normalize(flowModel == null ? null : flowModel.getCodingAgent());
        AgentMcpConfigRenderer renderer = agents.isSupported(codingAgent)
                ? renderersByFormat.get(agents.descriptor(codingAgent).getMcp().getFormat()) : null;
        if (renderer == null) {
            return new RenderedMcpConfig(Map.of(), List.of(), Map.of("mcp_refs", List.of()));
        }
        Path targetRoot = configRoot == null ? projectRoot : configRoot;
        McpRunSnapshot snapshot = readSnapshot(run == null ? null : run.getMcpSnapshotJson());
        McpRunSnapshot.NodeBinding binding = snapshot.nodeBindings().get(node == null ? null : node.getId());
        List<String> selectedRefs = binding == null ? List.of() : binding.resolvedRefs();
        Map<String, String> environment = resolveEnvironment(snapshot, selectedRefs);
        RenderedMcpConfig rendered = renderer.render(agents.mcpRequest(
                codingAgent,
                projectRoot,
                targetRoot,
                snapshot.settings(),
                selectedRefs
        ));
        writeFiles(targetRoot, rendered, agents.descriptor(codingAgent).getMcp().getMergeSections());
        return new RenderedMcpConfig(
                rendered.filesToWrite(),
                rendered.additionalCliArgs(),
                environment,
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

    private void writeFiles(Path configRoot, RenderedMcpConfig rendered, List<String> mergeSections) {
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
                String content = mergeExistingSettingsIfNeeded(path, entry, mergeSections);
                Files.writeString(path, content, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new ValidationException("Failed to write MCP config: " + entry.getKey());
            }
        }
    }

    private String mergeExistingSettingsIfNeeded(Path path, Map.Entry<Path, String> entry, List<String> mergeSections) throws IOException {
        if (mergeSections.isEmpty() || !Files.exists(path)) {
            return entry.getValue();
        }
        var existingNode = objectMapper.readTree(path.toFile());
        var renderedNode = objectMapper.readTree(entry.getValue());
        if (!(existingNode instanceof ObjectNode existing) || !(renderedNode instanceof ObjectNode rendered)) {
            throw new ValidationException("MCP settings to merge must be JSON objects: " + entry.getKey());
        }
        for (String section : mergeSections) {
            if (rendered.has(section)) existing.set(section, rendered.get(section));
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
            putLocalEnvironmentSecrets(result, ref, setting);
            putHttpSecrets(result, ref, setting);
        }
        return result;
    }

    private void putLocalEnvironmentSecrets(Map<String, String> result, String ref, McpRunSnapshot.Setting setting) {
        var environment = setting.config().get("environment");
        if (environment == null || !environment.isArray()) {
            return;
        }
        environment.forEach(entry -> {
            var value = entry.path("value");
            if (!isSecret(value)) {
                return;
            }
            String name = entry.path("name").asText();
            result.put(name, resolveSecret(value, ref, "env:" + name));
        });
    }

    private void putHttpSecrets(Map<String, String> result, String ref, McpRunSnapshot.Setting setting) {
        var config = setting.config();
        var auth = config.path("connection").path("auth");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText()) && isSecret(auth.path("token"))) {
            result.put(
                    McpEnvironmentNameUtil.bearerTokenName(auth.path("token"), ref),
                    resolveSecret(auth.path("token"), ref, "auth:bearer")
            );
        }
        var headers = config.get("headers");
        if (headers != null && headers.isArray()) {
            headers.forEach(entry -> {
                var value = entry.path("value");
                if (isSecret(value)) {
                    String headerName = entry.path("name").asText();
                    result.put(
                            McpEnvironmentNameUtil.headerSecretName(value, ref, headerName),
                            resolveSecret(value, ref, "header:" + headerName)
                    );
                }
            });
        }
    }

    private boolean isSecret(com.fasterxml.jackson.databind.JsonNode value) {
        return value != null && value.isObject() && "SECRET".equalsIgnoreCase(value.path("kind").asText());
    }

    private String resolveSecret(com.fasterxml.jackson.databind.JsonNode value, String ref, String binding) {
        String secretId = value.path("secret_id").asText("");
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

    private String normalize(String value) {
        return ru.hgd.sdlc.domain.shared.util.TextUtil.normalize(value);
    }
}

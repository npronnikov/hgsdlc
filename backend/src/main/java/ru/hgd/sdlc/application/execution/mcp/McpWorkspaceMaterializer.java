package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
            Path path = configRoot.resolve(entry.getKey()).normalize();
            if (!path.startsWith(configRoot.normalize())) {
                throw new ValidationException("MCP config path escapes config root");
            }
            try {
                Files.createDirectories(path.getParent());
                Files.writeString(path, entry.getValue(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new ValidationException("Failed to write MCP config: " + entry.getKey());
            }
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

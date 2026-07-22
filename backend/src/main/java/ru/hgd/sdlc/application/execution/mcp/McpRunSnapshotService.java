package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class McpRunSnapshotService {
    private final McpSettingsResolver resolver;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public McpRunSnapshotService(McpSettingsResolver resolver, ObjectMapper objectMapper) {
        this(resolver, objectMapper, Clock.systemUTC());
    }

    McpRunSnapshotService(McpSettingsResolver resolver, ObjectMapper objectMapper, Clock clock) {
        this.resolver = resolver;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public McpRunSnapshot createSnapshot(FlowModel flowModel, String codingAgent, Map<String, String> launchEnvironment) {
        McpSettingsResolver.EffectiveRegistry registry = resolver.resolve();
        Map<String, McpRunSnapshot.Setting> settings = new LinkedHashMap<>();
        Map<String, McpRunSnapshot.NodeBinding> nodeBindings = new LinkedHashMap<>();
        List<McpRunWarning> warnings = new ArrayList<>();
        Set<String> environmentNames = launchEnvironment == null ? Set.of() : launchEnvironment.keySet();

        for (NodeModel node : flowModel == null || flowModel.getNodes() == null ? List.<NodeModel>of() : flowModel.getNodes()) {
            if (!NodeKind.AI.equals(normalizeKind(node))) {
                continue;
            }
            List<String> requested = dedupe(node.getMcpRefs());
            List<String> resolved = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            for (String ref : requested) {
                String normalizedRef = McpSettingsResolver.normalize(ref);
                McpSettingsResolver.ResolvedSetting setting = registry.enabled(normalizedRef).orElse(null);
                if (setting == null) {
                    String code = registry.disabledContains(normalizedRef) ? "MCP_REF_DISABLED" : "MCP_REF_NOT_FOUND";
                    warnings.add(warning(node.getId(), normalizedRef, code));
                    skipped.add(normalizedRef);
                    continue;
                }
                List<String> missingEnv = setting.requiredEnv().stream()
                        .filter(name -> !environmentNames.contains(name))
                        .toList();
                if (!missingEnv.isEmpty()) {
                    warnings.add(new McpRunWarning(
                            node.getId(),
                            normalizedRef,
                            "MCP_REQUIRED_ENV_MISSING",
                            "MCP ref '" + normalizedRef + "' skipped because required environment variables are missing: "
                                    + String.join(", ", missingEnv)
                    ));
                    skipped.add(normalizedRef);
                    continue;
                }
                resolved.add(normalizedRef);
                settings.putIfAbsent(normalizedRef, new McpRunSnapshot.Setting(
                        setting.transport(),
                        setting.config(),
                        setting.requiredEnv()
                ));
            }
            nodeBindings.put(node.getId(), new McpRunSnapshot.NodeBinding(requested, resolved, skipped));
        }
        return new McpRunSnapshot(1, Instant.now(clock), settings, nodeBindings, warnings);
    }

    public String serialize(McpRunSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize MCP run snapshot", ex);
        }
    }

    private McpRunWarning warning(String nodeId, String ref, String code) {
        return new McpRunWarning(nodeId, ref, code, "MCP ref '" + ref + "' skipped: " + code);
    }

    private List<String> dedupe(List<String> refs) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (refs != null) {
            refs.stream()
                    .map(McpSettingsResolver::normalize)
                    .filter(ref -> !ref.isBlank())
                    .forEach(result::add);
        }
        return new ArrayList<>(result);
    }

    private String normalizeKind(NodeModel node) {
        String kind = node.getNodeKind() == null || node.getNodeKind().isBlank() ? node.getType() : node.getNodeKind();
        return kind == null ? "" : kind.trim().toLowerCase().replace('-', '_');
    }
}

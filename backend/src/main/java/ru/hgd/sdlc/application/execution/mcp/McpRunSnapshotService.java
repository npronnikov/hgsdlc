package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionCheckResult;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class McpRunSnapshotService {
    private final McpSettingsResolver resolver;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private McpPreflightHealthChecker healthChecker;

    @Autowired
    public McpRunSnapshotService(McpSettingsResolver resolver, ObjectMapper objectMapper) {
        this(resolver, objectMapper, Clock.systemUTC());
    }

    McpRunSnapshotService(McpSettingsResolver resolver, ObjectMapper objectMapper, Clock clock) {
        this.resolver = resolver;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Autowired(required = false)
    void setHealthChecker(McpPreflightHealthChecker healthChecker) {
        this.healthChecker = healthChecker;
    }

    public McpRunSnapshot createSnapshot(FlowModel flowModel, String codingAgent, Map<String, String> launchEnvironment) {
        return createSnapshot(null, flowModel, codingAgent, launchEnvironment, false);
    }

    public McpRunSnapshot createSnapshot(UUID projectId, FlowModel flowModel, String codingAgent,
            Map<String, String> launchEnvironment) {
        return createSnapshot(projectId, flowModel, codingAgent, launchEnvironment, true);
    }

    /** Check the same effective project registry used when a run snapshot is created. */
    public List<McpRefIssue> checkAvailability(UUID projectId, FlowModel flowModel) {
        McpSettingsResolver.EffectiveRegistry registry = resolver.resolve(projectId);
        List<McpRefIssue> issues = new ArrayList<>();
        for (NodeModel node : flowModel == null || flowModel.getNodes() == null
                ? List.<NodeModel>of() : flowModel.getNodes()) {
            if (!NodeKind.AI.equals(normalizeKind(node))) {
                continue;
            }
            for (String ref : dedupe(node.getMcpRefs())) {
                McpRefIssue issue = availabilityIssue(registry, node.getId(), ref);
                if (issue != null) {
                    issues.add(issue);
                    continue;
                }
                McpRefIssue healthIssue = healthIssue(registry, node.getId(), ref);
                if (healthIssue != null) {
                    issues.add(healthIssue);
                }
            }
        }
        return issues;
    }

    private McpRefIssue healthIssue(McpSettingsResolver.EffectiveRegistry registry, String nodeId, String ref) {
        if (healthChecker == null) {
            return null;
        }
        McpSettingsResolver.ResolvedSetting setting = registry.enabled(ref).orElse(null);
        McpConnectionCheckResult health = healthChecker.check(setting);
        if (health == null || health.status() == McpConnectionCheckResult.Status.OK) {
            return null;
        }
        if (health.isNetworkError()) {
            return new McpRefIssue(nodeId, ref, "MCP_ENDPOINT_UNREACHABLE", "WARNING");
        }
        return new McpRefIssue(nodeId, ref, "MCP_HANDSHAKE_FAILED", "BLOCKING");
    }

    private McpRunSnapshot createSnapshot(UUID projectId, FlowModel flowModel, String codingAgent,
            Map<String, String> launchEnvironment, boolean strict) {
        McpSettingsResolver.EffectiveRegistry registry = resolver.resolve(projectId);
        Map<String, McpRunSnapshot.Setting> settings = new LinkedHashMap<>();
        Map<String, McpRunSnapshot.NodeBinding> nodeBindings = new LinkedHashMap<>();
        List<McpRunWarning> warnings = new ArrayList<>();

        for (NodeModel node : flowModel == null || flowModel.getNodes() == null ? List.<NodeModel>of() : flowModel.getNodes()) {
            if (!NodeKind.AI.equals(normalizeKind(node))) {
                continue;
            }
            List<String> requested = dedupe(node.getMcpRefs());
            List<String> resolved = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            for (String ref : requested) {
                String normalizedRef = McpSettingsResolver.normalize(ref);
                McpRefIssue issue = availabilityIssue(registry, node.getId(), normalizedRef);
                if (issue != null) {
                    if (strict) {
                        throw new ValidationException("MCP ref '" + normalizedRef
                                + "' unavailable for project: " + issue.code());
                    }
                    warnings.add(warning(node.getId(), normalizedRef, issue.code()));
                    skipped.add(normalizedRef);
                    continue;
                }
                McpSettingsResolver.ResolvedSetting setting = registry.enabled(normalizedRef).orElseThrow();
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

    private McpRefIssue availabilityIssue(McpSettingsResolver.EffectiveRegistry registry, String nodeId, String ref) {
        if (registry.enabled(ref).isPresent()) {
            return null;
        }
        return new McpRefIssue(nodeId, ref,
                registry.disabledContains(ref) ? "MCP_REF_DISABLED" : "MCP_REF_NOT_FOUND");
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

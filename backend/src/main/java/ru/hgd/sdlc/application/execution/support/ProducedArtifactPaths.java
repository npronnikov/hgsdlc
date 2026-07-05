package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Computes the union, across all nodes of a run's flow, of workspace-relative paths declared as
 * {@code produced_artifacts}. Used to highlight (badge) produced files in the code tree and gate
 * changes list (see {@code docs/superpowers/specs/2026-07-05-hgsdlc-visibility-produced-artifacts-design.md}).
 *
 * <p>Flow-from-run resolution: reuses {@link GateDecisionPolicyService#parseFlowSnapshot(RunEntity)},
 * the same mechanism already used by {@code GateTransitionService}, {@code HumanTakeoverService} and
 * {@code GateDecisionService} to deserialize {@code run.getFlowSnapshotJson()} into a {@link FlowModel}.
 *
 * <p>Scope-to-path mapping for each declared {@link PathRequirement} (see {@link ArtifactPathResolver},
 * {@link RunWorkspacePaths}):
 * <ul>
 *   <li>{@code scope=project} — the declared {@code path} is already workspace-root-relative
 *       ({@link RunWorkspacePaths#resolveProjectScopeRoot(java.nio.file.Path)} is the workspace root
 *       itself), so it is used as-is (after normalization).</li>
 *   <li>{@code scope=run} — materialized artifacts are staged under
 *       {@code .hgsdlc/nodes/<nodeId>/attempt-<n>/<path>} ({@link RunWorkspacePaths#resolveNodeExecutionRoot}),
 *       but the attempt number is only known for a concrete {@code NodeExecutionEntity}, not for a
 *       statically declared node. Since this service computes a run-level, attempt-agnostic union of
 *       *declared* paths (not resolved paths for one specific execution/attempt), run-scoped entries are
 *       mapped to the attempt-agnostic prefix {@code .hgsdlc/nodes/<nodeId>/<path>}.</li>
 * </ul>
 * All paths are normalized: backslashes become {@code /}, and a leading {@code ./} is stripped.
 */
@Component
public class ProducedArtifactPaths {

    private final GateDecisionPolicyService gateDecisionPolicyService;

    public ProducedArtifactPaths(GateDecisionPolicyService gateDecisionPolicyService) {
        this.gateDecisionPolicyService = gateDecisionPolicyService;
    }

    public Set<String> declaredForRun(RunEntity run) {
        Set<String> result = new LinkedHashSet<>();
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        List<NodeModel> nodes = flowModel.getNodes();
        if (nodes == null) {
            return result;
        }
        for (NodeModel node : nodes) {
            if (node == null || node.getProducedArtifacts() == null) {
                continue;
            }
            for (PathRequirement requirement : node.getProducedArtifacts()) {
                String path = toWorkspaceRelativePath(node, requirement);
                if (path != null) {
                    result.add(path);
                }
            }
        }
        return result;
    }

    private String toWorkspaceRelativePath(NodeModel node, PathRequirement requirement) {
        if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
            return null;
        }
        String normalizedPath = normalize(requirement.getPath());
        if ("run".equals(defaultScope(requirement.getScope()))) {
            return normalize(".hgsdlc/nodes/" + node.getId() + "/" + normalizedPath);
        }
        return normalizedPath;
    }

    private String defaultScope(String scopeRaw) {
        String normalized = scopeRaw == null ? "" : scopeRaw.trim().toLowerCase(java.util.Locale.ROOT);
        return "project".equals(normalized) ? "project" : "run";
    }

    private String normalize(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }
}

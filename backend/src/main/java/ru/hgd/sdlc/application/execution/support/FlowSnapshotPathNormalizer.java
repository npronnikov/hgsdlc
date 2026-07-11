package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@Component
public class FlowSnapshotPathNormalizer {

    public FlowModel normalize(FlowModel flowModel) {
        if (flowModel == null || flowModel.isMultirepositoryEnabled()) {
            return flowModel;
        }
        List<NodeModel> nodes = flowModel.getNodes();
        if (nodes == null) {
            return flowModel;
        }
        for (NodeModel node : nodes) {
            normalizeExecutionContext(node.getExecutionContext());
            normalizePathRequirements(node.getProducedArtifacts());
            normalizePathRequirements(node.getExpectedMutations());
        }
        return flowModel;
    }

    private void normalizeExecutionContext(List<ExecutionContextEntry> entries) {
        if (entries == null) {
            return;
        }
        for (ExecutionContextEntry entry : entries) {
            if (entry != null && isProjectScope(entry.getScope())) {
                entry.setPath(toPrimaryRepositoryPath(entry.getPath()));
            }
        }
    }

    private void normalizePathRequirements(List<PathRequirement> requirements) {
        if (requirements == null) {
            return;
        }
        for (PathRequirement requirement : requirements) {
            if (requirement != null && isProjectScope(requirement.getScope())) {
                requirement.setPath(toPrimaryRepositoryPath(requirement.getPath()));
            }
        }
    }

    private boolean isProjectScope(String scope) {
        return "project".equals(TextUtil.normalize(scope));
    }

    private String toPrimaryRepositoryPath(String rawPath) {
        String value = TextUtil.trimToNull(rawPath);
        if (value == null) {
            return rawPath;
        }
        String normalized = value.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.equals(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG)
                || normalized.startsWith(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/")) {
            return normalized;
        }
        return RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/" + normalized;
    }
}

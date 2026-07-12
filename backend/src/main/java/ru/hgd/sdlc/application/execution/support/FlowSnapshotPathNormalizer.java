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
        return normalize(flowModel, RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
    }

    public FlowModel normalize(FlowModel flowModel, String repositoryAlias) {
        String alias = ru.hgd.sdlc.domain.project.RepositoryAlias.requireValid(repositoryAlias);
        if (flowModel == null || flowModel.isMultirepositoryEnabled()) {
            return flowModel;
        }
        List<NodeModel> nodes = flowModel.getNodes();
        if (nodes == null) {
            return flowModel;
        }
        for (NodeModel node : nodes) {
            normalizeExecutionContext(node.getExecutionContext(), alias);
            normalizePathRequirements(node.getProducedArtifacts(), alias);
            normalizePathRequirements(node.getExpectedMutations(), alias);
        }
        return flowModel;
    }

    private void normalizeExecutionContext(List<ExecutionContextEntry> entries, String alias) {
        if (entries == null) {
            return;
        }
        for (ExecutionContextEntry entry : entries) {
            if (entry != null && isProjectScope(entry.getScope())) {
                entry.setPath(toRepositoryPath(entry.getPath(), alias));
            }
        }
    }

    private void normalizePathRequirements(List<PathRequirement> requirements, String alias) {
        if (requirements == null) {
            return;
        }
        for (PathRequirement requirement : requirements) {
            if (requirement != null && isProjectScope(requirement.getScope())) {
                requirement.setPath(toRepositoryPath(requirement.getPath(), alias));
            }
        }
    }

    private boolean isProjectScope(String scope) {
        return "project".equals(TextUtil.normalize(scope));
    }

    private String toRepositoryPath(String rawPath, String alias) {
        String value = TextUtil.trimToNull(rawPath);
        if (value == null) {
            return rawPath;
        }
        String normalized = value.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.equals(alias) || normalized.startsWith(alias + "/")) {
            return normalized;
        }
        if (normalized.equals(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG)) {
            return alias;
        }
        if (normalized.startsWith(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/")) {
            if (RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG.equals(alias)) {
                return normalized;
            }
            return alias + "/" + normalized.substring((RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/").length());
        }
        return alias + "/" + normalized;
    }
}

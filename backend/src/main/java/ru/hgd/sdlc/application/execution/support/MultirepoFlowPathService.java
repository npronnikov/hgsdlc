package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Service
public class MultirepoFlowPathService {
    public Set<String> extractProjectPathAliases(FlowModel flow) {
        Set<String> aliases = new TreeSet<>();
        if (flow == null || flow.getNodes() == null) {
            return aliases;
        }
        for (NodeModel node : flow.getNodes()) {
            if (node == null) {
                continue;
            }
            if (node.getExecutionContext() != null) {
                for (ExecutionContextEntry entry : node.getExecutionContext()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        collectAlias(entry.getPath(), aliases);
                    }
                }
            }
            if (node.getProducedArtifacts() != null) {
                for (PathRequirement entry : node.getProducedArtifacts()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        collectAlias(entry.getPath(), aliases);
                    }
                }
            }
            if (node.getExpectedMutations() != null) {
                for (PathRequirement entry : node.getExpectedMutations()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        collectAlias(entry.getPath(), aliases);
                    }
                }
            }
        }
        return aliases;
    }

    public void validateAliasMapping(Set<String> flowAliases, Set<String> selectedAliases, Map<String, String> mapping) {
        Set<String> normalizedFlowAliases = new TreeSet<>(flowAliases == null ? Set.of() : flowAliases);
        Set<String> normalizedSelectedAliases = new TreeSet<>(selectedAliases == null ? Set.of() : selectedAliases);
        Map<String, String> normalizedMapping = mapping == null ? Map.of() : mapping;

        if (normalizedMapping.isEmpty()) {
            if (!normalizedFlowAliases.equals(normalizedSelectedAliases)) {
                throw new ValidationException("repository alias mapping is required when selected repository aliases differ from flow aliases");
            }
            return;
        }

        if (!normalizedMapping.keySet().equals(normalizedFlowAliases)) {
            throw new ValidationException("repository alias mapping keys must match flow repository aliases");
        }
        Set<String> mappedAliases = new TreeSet<>();
        for (Map.Entry<String, String> entry : normalizedMapping.entrySet()) {
            RepositoryAlias.requireValid(entry.getKey());
            String selectedAlias = RepositoryAlias.requireValid(entry.getValue());
            if (!normalizedSelectedAliases.contains(selectedAlias)) {
                throw new ValidationException("repository alias mapping target is not selected: " + selectedAlias);
            }
            if (!mappedAliases.add(selectedAlias)) {
                throw new ValidationException("repository alias mapping target is duplicated: " + selectedAlias);
            }
        }
        if (!mappedAliases.equals(normalizedSelectedAliases)) {
            throw new ValidationException("repository alias mapping values must match selected repository aliases");
        }
    }

    public void applyAliasMappingAndNormalizeSnapshot(FlowModel flow, Map<String, String> mapping) {
        if (flow == null || flow.getNodes() == null) {
            return;
        }
        Map<String, String> normalizedMapping = mapping == null ? Map.of() : mapping;
        for (NodeModel node : flow.getNodes()) {
            if (node == null) {
                continue;
            }
            if (node.getExecutionContext() != null) {
                for (ExecutionContextEntry entry : node.getExecutionContext()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        entry.setPath(normalizeMappedPath(entry.getPath(), normalizedMapping));
                    }
                }
            }
            if (node.getProducedArtifacts() != null) {
                for (PathRequirement entry : node.getProducedArtifacts()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        entry.setPath(normalizeMappedPath(entry.getPath(), normalizedMapping));
                    }
                }
            }
            if (node.getExpectedMutations() != null) {
                for (PathRequirement entry : node.getExpectedMutations()) {
                    if (entry != null && isProjectScope(entry.getScope())) {
                        entry.setPath(normalizeMappedPath(entry.getPath(), normalizedMapping));
                    }
                }
            }
        }
    }

    private void collectAlias(String path, Set<String> aliases) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return;
        }
        int colon = normalized.indexOf(':');
        if (colon <= 0 || colon >= normalized.length() - 1) {
            return;
        }
        aliases.add(RepositoryAlias.requireValid(normalized.substring(0, colon)));
    }

    private String normalizeMappedPath(String path, Map<String, String> mapping) {
        String normalized = TextUtil.trimToNull(path);
        if (normalized == null) {
            return path;
        }
        int colon = normalized.indexOf(':');
        if (colon <= 0 || colon >= normalized.length() - 1) {
            return normalized;
        }
        String flowAlias = RepositoryAlias.requireValid(normalized.substring(0, colon));
        String selectedAlias = mapping.getOrDefault(flowAlias, flowAlias);
        RepositoryAlias.requireValid(selectedAlias);
        return selectedAlias + "/" + normalized.substring(colon + 1);
    }

    private boolean isProjectScope(String scope) {
        return "project".equals(TextUtil.normalize(scope));
    }
}

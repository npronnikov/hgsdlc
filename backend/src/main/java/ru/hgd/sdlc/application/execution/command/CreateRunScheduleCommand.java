package ru.hgd.sdlc.application.execution.command;

import java.util.Map;
import java.util.List;
import java.util.UUID;

public record CreateRunScheduleCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        String cronExpr,
        String timezone,
        String overlapStrategy,
        List<String> repositoryAliases,
        Map<String, String> repositoryAliasMapping,
        String flowRepositoryAlias,
        Map<String, String> repositoryBranchOverrides,
        Map<String, String> externalGateBindings
) {
    public CreateRunScheduleCommand {
        outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
        repositoryAliases = repositoryAliases == null ? List.of() : List.copyOf(repositoryAliases);
        repositoryAliasMapping = repositoryAliasMapping == null ? Map.of() : Map.copyOf(repositoryAliasMapping);
        flowRepositoryAlias = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(flowRepositoryAlias);
        repositoryBranchOverrides = repositoryBranchOverrides == null ? Map.of() : Map.copyOf(repositoryBranchOverrides);
        externalGateBindings = externalGateBindings == null ? Map.of() : Map.copyOf(externalGateBindings);
    }

    public CreateRunScheduleCommand(UUID projectId, String targetBranch, String flowCanonicalName,
            String featureRequest, String aiSessionMode, String publishMode, String gateMode,
            String workBranch, Map<String, Object> env, List<RunOutboundHookEntry> outboundHooks,
            Boolean debugMode, String cronExpr, String timezone, String overlapStrategy,
            List<String> repositoryAliases, Map<String, String> repositoryAliasMapping,
            String flowRepositoryAlias, Map<String, String> repositoryBranchOverrides) {
        this(projectId, targetBranch, flowCanonicalName, featureRequest, aiSessionMode, publishMode,
                gateMode, workBranch, env, outboundHooks, debugMode, cronExpr, timezone,
                overlapStrategy, repositoryAliases, repositoryAliasMapping, flowRepositoryAlias,
                repositoryBranchOverrides, Map.of());
    }
}

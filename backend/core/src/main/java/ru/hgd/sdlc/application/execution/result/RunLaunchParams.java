package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RunLaunchParams(
        UUID runId,
        UUID projectId,
        String flowCanonicalName,
        String flowId,
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        boolean debugMode,
        Map<String, Object> env,
        List<UUID> outboundHookIds,
        List<String> repositoryAliases,
        String flowRepositoryAlias,
        Map<String, String> repositoryBranchOverrides,
        Map<String, String> repositoryAliasMapping,
        String runModel,
        Map<String, String> externalGateBindings,
        List<String> userFiles
) {
    public RunLaunchParams(
            UUID runId,
            UUID projectId,
            String flowCanonicalName,
            String flowId,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            boolean debugMode,
            Map<String, Object> env,
            List<UUID> outboundHookIds,
            List<String> repositoryAliases,
            String flowRepositoryAlias,
            Map<String, String> repositoryBranchOverrides,
            Map<String, String> repositoryAliasMapping,
            String runModel,
            List<String> userFiles
    ) {
        this(runId, projectId, flowCanonicalName, flowId, featureRequest, aiSessionMode, publishMode,
                gateMode, debugMode, env, outboundHookIds, repositoryAliases,
                flowRepositoryAlias, repositoryBranchOverrides, repositoryAliasMapping, runModel,
                Map.of(), userFiles);
    }

    public RunLaunchParams(
            UUID runId,
            UUID projectId,
            String flowCanonicalName,
            String flowId,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            boolean debugMode,
            Map<String, Object> env,
            List<UUID> outboundHookIds,
            List<String> repositoryAliases,
            String flowRepositoryAlias,
            Map<String, String> repositoryBranchOverrides,
            Map<String, String> repositoryAliasMapping
    ) {
        this(
                runId,
                projectId,
                flowCanonicalName,
                flowId,
                featureRequest,
                aiSessionMode,
                publishMode,
                gateMode,
                debugMode,
                env,
                outboundHookIds,
                repositoryAliases,
                flowRepositoryAlias,
                repositoryBranchOverrides,
                repositoryAliasMapping,
                null,
                Map.of(),
                List.of()
        );
    }
}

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
        String prCommitStrategy,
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
    public RunLaunchParams(
            UUID runId,
            UUID projectId,
            String flowCanonicalName,
            String flowId,
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String prCommitStrategy,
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
                prCommitStrategy,
                debugMode,
                env,
                outboundHookIds,
                repositoryAliases,
                flowRepositoryAlias,
                repositoryBranchOverrides,
                repositoryAliasMapping,
                null,
                List.of()
        );
    }
}

package ru.hgd.sdlc.application.execution.support;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RunLaunchSnapshot(
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        boolean debugMode,
        Map<String, Object> env,
        List<UUID> outboundHookIds,
        List<String> repositoryAliases,
        String flowRepositoryAlias,
        Map<String, String> repositoryAliasMapping,
        Map<String, String> repositoryBranchOverrides,
        String runModel,
        @com.fasterxml.jackson.annotation.JsonProperty("human_approval_contract") String humanApprovalContract,
        Map<String, String> externalGateBindings
) {
    public RunLaunchSnapshot(String featureRequest, String aiSessionMode, String publishMode, String gateMode,
            boolean debugMode, Map<String, Object> env, List<UUID> outboundHookIds,
            List<String> repositoryAliases, String flowRepositoryAlias, Map<String, String> repositoryAliasMapping,
            Map<String, String> repositoryBranchOverrides, String runModel) {
        this(featureRequest, aiSessionMode, publishMode, gateMode, debugMode, env,
                outboundHookIds, repositoryAliases, flowRepositoryAlias, repositoryAliasMapping,
                repositoryBranchOverrides, runModel, HumanApprovalContract.VERSION, null);
    }

    public RunLaunchSnapshot(
            String featureRequest,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            boolean debugMode,
            Map<String, Object> env,
            List<UUID> outboundHookIds,
            List<String> repositoryAliases,
            String flowRepositoryAlias,
            Map<String, String> repositoryAliasMapping,
            Map<String, String> repositoryBranchOverrides
    ) {
        this(
                featureRequest,
                aiSessionMode,
                publishMode,
                gateMode,
                debugMode,
                env,
                outboundHookIds,
                repositoryAliases,
                flowRepositoryAlias,
                repositoryAliasMapping,
                repositoryBranchOverrides,
                null,
                HumanApprovalContract.VERSION,
                null
        );
    }
}

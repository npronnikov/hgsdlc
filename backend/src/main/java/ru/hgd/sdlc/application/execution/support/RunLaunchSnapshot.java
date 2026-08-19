package ru.hgd.sdlc.application.execution.support;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RunLaunchSnapshot(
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
        Map<String, String> repositoryAliasMapping,
        Map<String, String> repositoryBranchOverrides
) {}

package ru.hgd.sdlc.application.execution.command;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record CreateRunCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String launchSource,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        UUID scheduleId,
        Instant scheduledFor,
        List<String> repositoryAliases,
        Map<String, String> repositoryAliasMapping,
        String flowRepositoryAlias,
        Map<String, String> repositoryBranchOverrides,
        String runModel,
        Boolean confirmModelReplacements,
        List<RunModelReplacementEntry> confirmedModelReplacements,
        List<UserFilePayload> userFiles
) {
    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            List<RunOutboundHookEntry> outboundHooks,
            Boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor,
            List<String> repositoryAliases,
            Map<String, String> repositoryAliasMapping,
            String flowRepositoryAlias,
            Map<String, String> repositoryBranchOverrides,
            String runModel,
            Boolean confirmModelReplacements
    ) {
        this(
                projectId, targetBranch, flowCanonicalName, featureRequest, launchSource,
                aiSessionMode, publishMode, gateMode, workBranch, prCommitStrategy, env,
                outboundHooks, debugMode, scheduleId, scheduledFor, repositoryAliases,
                repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides,
                runModel, confirmModelReplacements, List.of(), List.of()
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            List<RunOutboundHookEntry> outboundHooks,
            Boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor,
            List<String> repositoryAliases,
            Map<String, String> repositoryAliasMapping,
            String flowRepositoryAlias,
            Map<String, String> repositoryBranchOverrides
    ) {
        this(
                projectId, targetBranch, flowCanonicalName, featureRequest, launchSource,
                aiSessionMode, publishMode, gateMode, workBranch, prCommitStrategy, env,
                outboundHooks, debugMode, scheduleId, scheduledFor, repositoryAliases,
                repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides,
                null, false, List.of(), List.of()
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            List<RunOutboundHookEntry> outboundHooks,
            Boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                env,
                outboundHooks,
                debugMode,
                scheduleId,
                scheduledFor,
                List.of(),
                Map.of(),
                null,
                Map.of(),
                null,
                false,
                List.of(),
                List.of()
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            Boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                env,
                List.of(),
                debugMode,
                scheduleId,
                scheduledFor,
                List.of(),
                Map.of(),
                null,
                Map.of(),
                null,
                false
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                env,
                List.of(),
                debugMode,
                null,
                null,
                List.of(),
                Map.of(),
                null,
                Map.of(),
                null,
                false
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                null,
                List.of(),
                debugMode,
                null,
                null,
                List.of(),
                Map.of(),
                null,
                Map.of(),
                null,
                false
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String workBranch,
            String prCommitStrategy,
            Boolean debugMode
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                null,
                workBranch,
                prCommitStrategy,
                null,
                List.of(),
                debugMode,
                null,
                null,
                List.of(),
                Map.of(),
                null,
                Map.of(),
                null,
                false
        );
    }

    public CreateRunCommand(
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String featureRequest,
            String launchSource,
            String aiSessionMode,
            String publishMode,
            String gateMode,
            String workBranch,
            String prCommitStrategy,
            Map<String, Object> env,
            List<RunOutboundHookEntry> outboundHooks,
            Boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor,
            List<String> repositoryAliases,
            Map<String, String> repositoryAliasMapping,
            Map<String, String> repositoryBranchOverrides
    ) {
        this(
                projectId,
                targetBranch,
                flowCanonicalName,
                featureRequest,
                launchSource,
                aiSessionMode,
                publishMode,
                gateMode,
                workBranch,
                prCommitStrategy,
                env,
                outboundHooks,
                debugMode,
                scheduleId,
                scheduledFor,
                repositoryAliases,
                repositoryAliasMapping,
                null,
                repositoryBranchOverrides,
                null,
                false
        );
    }

    public CreateRunCommand {
        outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
        repositoryAliases = repositoryAliases == null ? List.of() : List.copyOf(repositoryAliases);
        repositoryAliasMapping = repositoryAliasMapping == null ? Map.of() : Map.copyOf(repositoryAliasMapping);
        flowRepositoryAlias = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(flowRepositoryAlias);
        repositoryBranchOverrides = repositoryBranchOverrides == null ? Map.of() : Map.copyOf(repositoryBranchOverrides);
        runModel = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(runModel);
        userFiles = userFiles == null ? List.of() : List.copyOf(userFiles);
    }
}

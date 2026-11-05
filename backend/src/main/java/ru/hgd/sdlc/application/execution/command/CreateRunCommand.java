package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;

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
        List<UserFilePayload> userFiles,
        Map<String, String> externalGateBindings
) {

    /** Арность мастера до late-binding внешних гейтов: биндинги не заданы (AUTO_SINGLE). */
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
                env,
                outboundHooks,
                debugMode,
                scheduleId,
                scheduledFor,
                repositoryAliases,
                repositoryAliasMapping,
                flowRepositoryAlias,
                repositoryBranchOverrides,
                runModel,
                confirmModelReplacements,
                confirmedModelReplacements,
                userFiles,
                null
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
                aiSessionMode, publishMode, gateMode, workBranch, env,
                outboundHooks, debugMode, scheduleId, scheduledFor, repositoryAliases,
                repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides,
                runModel, confirmModelReplacements, List.of(), List.of(), Map.of()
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
                aiSessionMode, publishMode, gateMode, workBranch, env,
                outboundHooks, debugMode, scheduleId, scheduledFor, repositoryAliases,
                repositoryAliasMapping, flowRepositoryAlias, repositoryBranchOverrides,
                null, false, List.of(), List.of(), Map.of()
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
                List.of(),
                Map.of()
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
                false,
                List.of(),
                List.of(),
                Map.of()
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
                false,
                List.of(),
                List.of(),
                Map.of()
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
                false,
                List.of(),
                List.of(),
                Map.of()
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
                false,
                List.of(),
                List.of(),
                Map.of()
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
                false,
                List.of(),
                List.of(),
                Map.of()
        );
    }

    public CreateRunCommand {
        // V12: null-элементы/значения отклоняются как 400 до immutable copy
        // (List/Map.copyOf бросает NPE, который ушёл бы в 500).
        ViolationCollector collector = new ViolationCollector();
        StorageConstraints.noNullElements(collector, outboundHooks, "/outbound_hooks", "outbound_hooks");
        StorageConstraints.noNullElements(collector, repositoryAliases, "/repository_aliases", "repository_aliases");
        StorageConstraints.noNullEntries(collector, repositoryAliasMapping,
                "/repository_alias_mapping", "repository_alias_mapping");
        StorageConstraints.noNullEntries(collector, repositoryBranchOverrides,
                "/repository_branch_overrides", "repository_branch_overrides");
        StorageConstraints.noNullElements(collector, userFiles, "/user_files", "user_files");
        StorageConstraints.noNullEntries(collector, externalGateBindings,
                "/external_gate_bindings", "external_gate_bindings");
        collector.throwIfAny();
        outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
        repositoryAliases = repositoryAliases == null ? List.of() : List.copyOf(repositoryAliases);
        repositoryAliasMapping = repositoryAliasMapping == null ? Map.of() : Map.copyOf(repositoryAliasMapping);
        flowRepositoryAlias = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(flowRepositoryAlias);
        repositoryBranchOverrides = repositoryBranchOverrides == null ? Map.of() : Map.copyOf(repositoryBranchOverrides);
        runModel = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(runModel);
        userFiles = userFiles == null ? List.of() : List.copyOf(userFiles);
        externalGateBindings = externalGateBindings == null ? Map.of() : Map.copyOf(externalGateBindings);
    }
}

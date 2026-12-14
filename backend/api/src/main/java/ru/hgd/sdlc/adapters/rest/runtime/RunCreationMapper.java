package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunModelCatalogConfirmation;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

public class RunCreationMapper {
    private final RunSnapshotJson snapshotJson;

    public RunCreationMapper(ObjectMapper objectMapper) {
        this.snapshotJson = new RunSnapshotJson(objectMapper);
    }

    public CreateRunCommand toCreateRunCommand(
            RunCreationController.RunCreateRequest request,
            UUID projectId,
            RunLaunchSource launchSource
    ) {
        return new CreateRunCommand(
                projectId,
                null,
                request.flowCanonicalName(),
                request.featureRequest(),
                launchSource.apiValue(),
                request.aiSessionMode(),
                request.publishMode(),
                request.gateMode(),
                request.workBranch(),
                request.env(),
                request.outboundHooks() == null ? List.of() : request.outboundHooks().stream()
                        .map(hook -> new RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                null,
                null,
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides(),
                request.runModel(),
                request.confirmModelReplacements(),
                modelReplacements(request.confirmedModelReplacements()),
                userFilePayloads(request.userFiles()),
                request.externalGateBindings(),
                request.expectedDraftResourceVersion(),
                modelCatalogConfirmation(request.modelCatalogConfirmation())
        );
    }

    private RunModelCatalogConfirmation modelCatalogConfirmation(RunCreationController.ModelCatalogConfirmationRequest request) {
        return request == null ? null : new RunModelCatalogConfirmation(
                request.schemaVersion(), request.profileKey(), request.catalogRevision());
    }

    private List<UserFilePayload> userFilePayloads(List<RunCreationController.UserFileRequest> userFiles) {
        if (userFiles == null) {
            return List.of();
        }
        return userFiles.stream()
                .map(file -> {
                    if (file == null) {
                        throw new ValidationException("invalid content_base64 for user file: null");
                    }
                    return new UserFilePayload(file.name(), file.contentBase64());
                })
                .toList();
    }

    private List<RunModelReplacementEntry> modelReplacements(
            List<RunCreationController.ConfirmedModelReplacementRequest> replacements
    ) {
        if (replacements == null) {
            return List.of();
        }
        return replacements.stream()
                .filter(java.util.Objects::nonNull)
                .map(item -> new RunModelReplacementEntry(
                        item.nodeId(),
                        item.configuredModel(),
                        item.effectiveModel()
                ))
                .toList();
    }

    public RunCreationController.RunCreateResponse toRunCreateResponse(RunEntity run) {
        return new RunCreationController.RunCreateResponse(
                run.getId(),
                run.getStatus().name().toLowerCase(),
                run.getFlowCanonicalName(),
                run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                run.getRunSessionId(),
                run.getResourceVersion(),
                snapshotJson.mcpWarnings(run.getMcpSnapshotJson()),
                snapshotJson.parse(run.getModelResolutionJson())
        );
    }
}

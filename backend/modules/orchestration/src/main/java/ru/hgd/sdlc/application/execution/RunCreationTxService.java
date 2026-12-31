package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand.ApiKeyOrigin;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@RequiredArgsConstructor
public class RunCreationTxService {
    private final RunCreationGuard creationGuard;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ExternalGateBindingService externalGateBindingService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final CatalogExecutionSnapshots catalogSnapshots;

    @Transactional(propagation = Propagation.REQUIRED,
            noRollbackFor = RunParallelismConflictException.class)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            String modelResolutionJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String environmentJson,
            String launchParamsJson,
            String createdBy,
            ApiKeyOrigin apiKey,
            Instant createdAt,
            RunGateMode gateMode,
            boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor,
            List<RunRepositoryEntity> repositories,
            String mcpSnapshotJson,
            FlowModel flowModel,
            Map<String, String> externalGateChoices,
            String debugFlowBaselineJson,
            Consumer<RunEntity> insertOwnedRun,
            FlowVersion preparedFlow,
            CatalogExecutionSnapshots.Snapshot benchmarkSnapshot
    ) {
        creationGuard.check(projectId, targetBranch, debugMode, launchSource);
        RunEntity entity = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch(targetBranch)
                .flowCanonicalName(flowCanonicalName)
                .flowSnapshotJson(flowSnapshotJson)
                .catalogSnapshotJson(catalogSnapshots.captureRun(preparedFlow, flowModel, benchmarkSnapshot))
                .debugFlowBaselineJson(debugFlowBaselineJson)
                .modelResolutionJson(modelResolutionJson)
                .checkpointMode("PER_ATTEMPT")
                .launchSource(launchSource)
                .benchmarkProtected(launchSource == RunLaunchSource.BENCHMARK)
                .aiSessionMode(aiSessionMode)
                .runSessionId(runSessionId)
                .publishMode(publishMode)
                .workBranch(workBranch)
                .publishStatus(publishStatus)
                .status(RunStatus.CREATED)
                .currentNodeId(currentNodeId)
                .featureRequest(featureRequest)
                .environmentJson(environmentJson)
                .launchParamsJson(launchParamsJson)
                .contextFileManifestJson("[]")
                .scheduleId(scheduleId)
                .scheduledFor(scheduledFor)
                .mcpSnapshotJson(mcpSnapshotJson)
                .createdBy(createdBy)
                .apiKeyId(apiKey == null ? null : apiKey.keyId())
                .createdAt(createdAt)
                .gateMode(gateMode)
                .debugMode(debugMode)
                .build();
        insertOwnedRun.accept(entity);
        if (repositories != null && !repositories.isEmpty()) {
            runRepositoryRepository.saveAll(repositories);
        }
        externalGateBindingService.bindForRun(runId, flowModel, externalGateChoices);
        var payload = jsonPayloads.mapOf(
                "project_id", projectId,
                "target_branch", targetBranch,
                "flow_canonical_name", flowCanonicalName,
                "launch_source", launchSource == null ? null : launchSource.apiValue(),
                "ai_session_mode", aiSessionMode == null ? null : aiSessionMode.apiValue(),
                "run_session_id", runSessionId,
                "publish_mode", publishMode == null ? null : publishMode.name().toLowerCase(Locale.ROOT),
                "gate_mode", gateMode == null ? null : gateMode.name().toLowerCase(Locale.ROOT),
                "work_branch", workBranch
        );
        ActorType actorType = ActorType.HUMAN;
        String actorId = createdBy;
        if (apiKey != null) {
            actorType = apiKey.actorUserId() == null ? ActorType.SYSTEM : ActorType.HUMAN;
            actorId = (apiKey.actorUserId() == null ? apiKey.keyId() : apiKey.actorUserId()).toString();
            payload.put("api_key_id", apiKey.keyId());
            payload.put("api_key_name", apiKey.keyName());
            payload.put("api_key_created_by", apiKey.createdBy());
        }
        auditTxService.appendAuditInCurrentTransaction(
                runId, null, null, "run_created", actorType, actorId, payload, clockPort.now());
        return entity;
    }
}

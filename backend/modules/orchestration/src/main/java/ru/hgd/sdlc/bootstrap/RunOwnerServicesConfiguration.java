package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunPrObservationReaderImpl;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.service.RunFileEditService;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceQueryService;
import ru.hgd.sdlc.application.execution.service.WorkerOperatorDrain;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.application.execution.support.GateAssigneePolicy;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;

@Configuration(proxyBeanMethods = false)
@Import({AuthorizationService.class, RunWorkspaceQueryService.class, RunOwnerDataQueryService.class, GateArtifactSelection.class,
        RunFileEditService.class, RunUserFilePreparation.class, WorkerPlacementService.class, GateAssigneePolicy.class,
        HumanApprovalContract.class, JsonPayloads.class, DebugContinuationGuard.class, DebugPublishStopGuard.class,
        CurrentRunLineService.class, RunWorkflowLockService.class, WorkerOperatorDrain.class, RunPrObservationReaderImpl.class})
public class RunOwnerServicesConfiguration {
}

package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationController;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationDispatch;
import ru.hgd.sdlc.application.execution.service.DebugContinuationQueryService;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;

@Import({WorkerDebugContinuationController.class, DebugContinuationService.class, DebugContinuationQueryService.class,
        DebugContinuationOptionsService.class, DebugFlowCompatibilityService.class, RunLaunchDataConfiguration.class,
        FlowReferenceValidationService.class, McpFlowReferenceValidator.class})
public class WorkerDebugContinuationConfiguration {
    @Bean
    DebugContinuationDispatch debugContinuationDispatch(OwnedRunDispatcher dispatcher, WorkerRegistrationSession session,
            DebugWorkerEpochService epochs) {
        return (runId, epoch) -> epochs.isCurrent(runId, epoch) && dispatcher.wake(session.identity(), runId);
    }
}

package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationDispatch;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.DebugContinuationQueryService;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.LocalDebugContinuationWorker;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;

@Import({DebugContinuationService.class, DebugContinuationQueryService.class, DebugContinuationTxService.class,
        DebugContinuationOptionsService.class, DebugFlowCompatibilityService.class, RunLaunchDataConfiguration.class,
        FlowReferenceValidationService.class, McpFlowReferenceValidator.class, DebugWorkerEpochService.class})
public class WorkerDebugContinuationConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    LocalDebugContinuationWorker localDebugContinuationWorker(WorkerRegistrationSession session,
            RunWorkerQueueRepository queue, RunActivityRegistry activities, OwnedRunDispatcher dispatcher) {
        return new LocalDebugContinuationWorker(session, queue, activities, dispatcher);
    }

    @Bean
    DebugContinuationDispatch debugContinuationDispatch(OwnedRunDispatcher dispatcher, WorkerRegistrationSession session,
            DebugWorkerEpochService epochs) {
        return (runId, epoch) -> epochs.isCurrent(runId, epoch) && dispatcher.wake(session.identity(), runId);
    }
}

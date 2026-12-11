package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatchStages;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWorker;


@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
@Import({OwnedRunStopService.class, WorkerSettingsConfiguration.class,
        WorkerOwnedDispatchConfiguration.class, WorkerRuntimeTimersConfiguration.class})
class WorkerRuntimeConfiguration {
    @Bean
    OwnedRunDispatchStages ownedRunDispatchStages(OwnedRunWorkspacePreparation workspace, RunStepService steps,
            OwnedAcpAttemptStart acpStart, OwnedAcpClarification clarification, RunPublishService publish,
            ObjectProvider<OwnedExternalGateWorker> externalGates) {
        return new OwnedRunDispatchStages() {
            @Override
            public void advance(DispatchableRun next) {
                switch (next.stage()) {
                    case CREATED -> workspace.prepare(next.fence());
                    case QUEUED -> steps.processOwnedExecutionStep(next.fence(), acpStart, clarification);
                    case WAITING_PUBLISH -> publish.publishOwned(next.fence());
                    case WAITING_EXTERNAL_GATE -> externalGates.getObject().process(next.fence());
                    case STOPPING -> throw new IllegalStateException("Stop must use the control executor");
                }
            }

            @Override
            public boolean continuesOwnedAiSection(RunWork previous, RunWork next) {
                return steps.continuesOwnedAiSection(previous, next);
            }
        };
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "standalone", matchIfMissing = true)
    RunWorkerAdapter localOwnedRunWakeAdapter(ObjectProvider<OwnedRunDispatcher> dispatchers) {
        return runId -> dispatchers.getObject().wake(runId);
    }
}

package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction;
import ru.hgd.sdlc.application.execution.port.out.OwnedExternalGateAction;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatchStages;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, RuntimeRole.class})
public class WorkerOwnedDispatchConfiguration {
    @Bean
    OwnedRunStepAction ownedRunStepAction(RunStepService steps, OwnedAcpAttemptStart acpStart,
            OwnedAcpClarification clarification) {
        return new OwnedRunStepAction() {
            @Override
            public void process(RunWork work) {
                steps.processOwnedExecutionStep(work, acpStart, clarification);
            }

            @Override
            public boolean continuesOwnedAiSection(RunWork previous, RunWork next) {
                return steps.continuesOwnedAiSection(previous, next);
            }
        };
    }

    @Bean
    OwnedRunDispatchStages ownedRunDispatchStages(OwnedRunWorkspacePreparation workspace, OwnedRunStepAction steps,
            RunPublishService publish, OwnedExternalGateAction gates) {
        return new OwnedRunDispatchStages(workspace, steps, publish, gates);
    }

    @Bean
    WorkerControlExecutor workerControlExecutor() {
        return new WorkerControlExecutor(new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(100), Thread.ofPlatform().name("owned-run-control-", 0).factory()));
    }

    @Bean
    OwnedRunDispatcher ownedRunDispatcher(WorkerRegistrationSession session, RunWorkerQueueRepository queue,
            @Qualifier("applicationTaskExecutor") Executor executor, WorkerRunProcesses processes,
            OwnedRunDispatchStages stages, AcpProcessLifecyclePort acp, OwnedRunStopFinalizer stops,
            WorkerControlExecutor controls, RunActivityRegistry activities) {
        var stop = new OwnedRunStopHandler(controls.executor(), processes, acp, stops,
                WorkerRuntimeLifecycle.PROCESS_STOP_TIMEOUT,
                work -> queue.findOwnedRun(session.identity(), work.runId())
                        .filter(current -> current.status() == RunStatus.STOPPING && current.fence().equals(work)).isPresent());
        return new OwnedRunDispatcher(session.identity(), queue, session::acceptsWork, executor,
                stages::advance, stop, activities, stages::continuesOwnedAiSection);
    }

    record WorkerControlExecutor(ExecutorService executor) implements AutoCloseable {
        @Override
        public void close() {
            executor.shutdownNow();
        }
    }
}

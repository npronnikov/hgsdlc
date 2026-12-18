package ru.hgd.sdlc.bootstrap.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGatePolling;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'api' && ${hgsdlc.scheduler.enabled:false}")
public class WorkerSchedulerConfiguration {
    @Bean
    WorkerSchedulerReceiver workerSchedulerReceiver(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            RunActivityRegistry activities, OwnedRunDispatcher dispatcher, SchedulerInvocationJournal journal,
            SchedulerInvocationExecutor executor) {
        return new WorkerSchedulerReceiver(session, registry, activities, dispatcher, journal, executor);
    }

    @Bean
    ScheduledJobHandler workerPrQueue(WorkerRegistrationSession session, RunActivityRegistry activities,
            WorkerRegistryRepository registry, RunPrStateService service, RunWorkerQueueRepository queue,
            RunPrMergeTransitions transitions) {
        return handler(SchedulerJobName.PR_QUEUE, session, activities, registry,
                () -> service.pollAwaitingMergeRuns(session, queue, transitions));
    }

    @Bean
    ScheduledJobHandler workerBenchmarkDispatch(WorkerRegistrationSession session, RunActivityRegistry activities,
            WorkerRegistryRepository registry, OwnedBenchmarkDispatcher candidates, OwnedBenchmarkGateDispatch gates) {
        return handler(SchedulerJobName.BENCHMARK_DISPATCH, session, activities, registry, () -> {
            try {
                candidates.tick();
            } catch (SchedulerLeaseLostException lost) {
                throw lost;
            } catch (RuntimeException candidateFailure) {
                // Candidate preparation and gate handling are independent scans under the same lease.
                try {
                    WorkerSchedulerFence.check();
                    gates.tick();
                } catch (SchedulerLeaseLostException lost) {
                    lost.addSuppressed(candidateFailure);
                    throw lost;
                } catch (RuntimeException gateFailure) {
                    if (gateFailure != candidateFailure) {
                        candidateFailure.addSuppressed(gateFailure);
                    }
                }
                throw candidateFailure;
            }
            WorkerSchedulerFence.check();
            gates.tick();
        });
    }

    @Bean
    ScheduledJobHandler workerBenchmarkEvidence(WorkerRegistrationSession session, RunActivityRegistry activities,
            WorkerRegistryRepository registry, OwnedBenchmarkEvidenceService evidence) {
        return handler(SchedulerJobName.BENCHMARK_EVIDENCE, session, activities, registry, evidence::collectPending);
    }

    @Bean
    ScheduledJobHandler workerBenchmarkJudge(WorkerRegistrationSession session, RunActivityRegistry activities,
            WorkerRegistryRepository registry, OwnedBenchmarkJudge judge) {
        return handler(SchedulerJobName.BENCHMARK_JUDGE, session, activities, registry, judge::tick);
    }

    @Bean
    ScheduledJobHandler workerExternalGatePoll(WorkerRegistrationSession session, RunActivityRegistry activities,
            WorkerRegistryRepository registry, OwnedExternalGatePolling polling) {
        return handler(SchedulerJobName.WORKER_EXTERNAL_GATE_POLL, session, activities, registry, polling::pollScheduled);
    }

    private static ScheduledJobHandler handler(SchedulerJobName job, WorkerRegistrationSession session,
            RunActivityRegistry activities, WorkerRegistryRepository registry, Runnable scan) {
        return new ScheduledJobHandler() {
            @Override public SchedulerJobName job() { return job; }

            @Override public SchedulerJobResult execute(Context context) {
                var identity = session.identity();
                if (!context.target().equals(SchedulerTarget.worker(identity.workerId(), identity.incarnationId()))
                        || !session.acceptsWork() || !activities.admitsNewWork()
                        || registry.findByWorkerId(identity.workerId()).filter(row ->
                                row.state() == WorkerRegistryRepository.State.READY
                                        && row.registration().identity().equals(identity)).isEmpty()) {
                    return SchedulerJobResult.deferred("WORKER_NOT_READY");
                }
                return SchedulerJobResult.succeeded(WorkerSchedulerFence.run(context, scan));
            }
        };
    }
}

package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReportTimer;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry.Step;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'api'")
public class WorkerSystemJobs {
    public WorkerSystemJobs(JobRegistry jobs, Environment environment) {
        if (SystemJobs.legacyTimers(environment)) {
            jobs.fixedDelay(SystemJobs.RUN_SCHEDULE_DISPATCH, RunScheduleDispatchJob.class, job -> job::dispatchDueSchedules);
            jobs.fixedDelay(SystemJobs.PR_QUEUE, RunPrStateService.class, job -> job::pollAwaitingMergeRuns);
            jobs.fixedDelay(SystemJobs.BENCHMARK_DISPATCH,
                    new Step<>(OwnedBenchmarkDispatcher.class, job -> job::tick),
                    new Step<>(OwnedBenchmarkGateDispatch.class, job -> job::tick));
            jobs.fixedDelay(SystemJobs.BENCHMARK_EVIDENCE, OwnedBenchmarkEvidenceService.class, job -> job::collectPending);
            jobs.fixedDelay(SystemJobs.BENCHMARK_JUDGE,
                    new Step<>(OwnedBenchmarkJudge.class, job -> job::tick),
                    new Step<>(WorkerBenchmarkReportTimer.class, job -> job::publish));
        }
        jobs.fixedDelay(SystemJobs.ACP_PROCESS_SWEEP, AcpProcessSweeper.class, job -> job::sweepStaleProcesses);
        jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, AcpProcessLauncher.class, job -> job::retryDeferredCleanup);
        jobs.fixedDelay(SystemJobs.ASSISTANT_ACP_SESSION_SWEEP, AssistantAcpSessionStore.class,
                job -> job::sweepIdleAssistantSessions);
    }
}

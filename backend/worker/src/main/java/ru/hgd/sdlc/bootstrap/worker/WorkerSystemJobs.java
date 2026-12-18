package ru.hgd.sdlc.bootstrap.worker;

import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityIntegrityService;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReportTimer;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry.Step;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

public class WorkerSystemJobs {
    public WorkerSystemJobs(JobRegistry jobs) {
        jobs.fixedDelay(SystemJobs.RUN_SCHEDULE_DISPATCH, RunScheduleDispatchJob.class, job -> job::dispatchDueSchedules);
        jobs.fixedDelay(SystemJobs.PR_QUEUE,
                new Step<>(RunPrStateService.class, job -> job::pollAwaitingMergeRuns),
                new Step<>(PublicationPrPollService.class, job -> job::pollPrMergeStatus));
        jobs.fixedDelay(SystemJobs.BENCHMARK_DISPATCH,
                new Step<>(OwnedBenchmarkDispatcher.class, job -> job::tick),
                new Step<>(OwnedBenchmarkGateDispatch.class, job -> job::tick));
        jobs.fixedDelay(SystemJobs.BENCHMARK_EVIDENCE, OwnedBenchmarkEvidenceService.class, job -> job::collectPending);
        jobs.fixedDelay(SystemJobs.BENCHMARK_JUDGE,
                new Step<>(OwnedBenchmarkJudge.class, job -> job::tick),
                new Step<>(WorkerBenchmarkReportTimer.class, job -> job::publish));
        jobs.fixedDelay(SystemJobs.ACP_PROCESS_SWEEP, AcpProcessSweeper.class, job -> job::sweepStaleProcesses);
        jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, AcpProcessLauncher.class, job -> job::retryDeferredCleanup);
        jobs.fixedDelay(SystemJobs.ASSISTANT_ACP_SESSION_SWEEP, AssistantAcpSessionStore.class,
                job -> job::sweepIdleAssistantSessions);
        jobs.cron(SystemJobs.USER_ACTIVITY_CLEANUP, UserActivityCleanupJob.class, job -> job::cleanup);
        jobs.cron(SystemJobs.USER_ACTIVITY_INTEGRITY_CHECK, UserActivityIntegrityService.class, job -> job::check);
    }
}

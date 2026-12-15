package ru.hgd.sdlc.bootstrap.worker;

import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterSecretCleanupJob;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReportTimer;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

public class WorkerSystemJobs {
    public WorkerSystemJobs(JobRegistry jobs) {
        jobs.fixedDelay(SystemJobs.RUN_SCHEDULE_DISPATCH, RunScheduleDispatchJob.class, job -> job::dispatchDueSchedules);
        jobs.fixedDelay(SystemJobs.RUN_PR_STATE, RunPrStateService.class, job -> job::pollAwaitingMergeRuns);
        jobs.fixedDelay(SystemJobs.PUBLICATION_PR_POLL, PublicationPrPollService.class, job -> job::pollPrMergeStatus);
        jobs.fixedDelay(SystemJobs.EXTERNAL_ADAPTER_SECRET_CLEANUP, ExternalAdapterSecretCleanupJob.class,
                job -> job::retryPending);
        jobs.fixedDelay(SystemJobs.BENCHMARK_DISPATCH, OwnedBenchmarkDispatcher.class, job -> job::tick);
        jobs.fixedDelay(SystemJobs.BENCHMARK_GATE_DISPATCH, OwnedBenchmarkGateDispatch.class, job -> job::tick);
        jobs.fixedDelay(SystemJobs.BENCHMARK_EVIDENCE, OwnedBenchmarkEvidenceService.class, job -> job::collectPending);
        jobs.fixedDelay(SystemJobs.BENCHMARK_JUDGE, OwnedBenchmarkJudge.class, job -> job::tick);
        jobs.fixedDelay(SystemJobs.BENCHMARK_REPORT, WorkerBenchmarkReportTimer.class, job -> job::publish);
        jobs.fixedDelay(SystemJobs.ACP_PROCESS_SWEEP, AcpProcessSweeper.class, job -> job::sweepStaleProcesses);
        jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, AcpProcessLauncher.class, job -> job::retryDeferredCleanup);
        jobs.fixedDelay(SystemJobs.ASSISTANT_ACP_SESSION_SWEEP, AssistantAcpSessionStore.class,
                job -> job::sweepIdleAssistantSessions);
        jobs.fixedDelay(SystemJobs.WORKSPACE_CLEANUP_QUEUE, WorkerWorkspaceCleanupExecutor.class, job -> job::poll);
    }
}

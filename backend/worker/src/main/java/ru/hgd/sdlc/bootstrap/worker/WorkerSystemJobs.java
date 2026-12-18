package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'api'")
public class WorkerSystemJobs {
    public WorkerSystemJobs(JobRegistry jobs) {
        jobs.fixedDelay(SystemJobs.ACP_PROCESS_SWEEP, AcpProcessSweeper.class, job -> job::sweepStaleProcesses);
        jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, AcpProcessLauncher.class, job -> job::retryDeferredCleanup);
        jobs.fixedDelay(SystemJobs.ASSISTANT_ACP_SESSION_SWEEP, AssistantAcpSessionStore.class,
                job -> job::sweepIdleAssistantSessions);
    }
}

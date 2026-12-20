package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpDeferredCleanup;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' != 'api'")
public class WorkerSystemJobs {
    public WorkerSystemJobs(JobRegistry jobs) {
        jobs.fixedDelay(SystemJobs.ACP_DEFERRED_CLEANUP, AcpDeferredCleanup.class, job -> job::retry);
    }
}

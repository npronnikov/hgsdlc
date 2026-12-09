package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedRunStartupRecovery {
    private static final int PAGE_SIZE = 100;

    private final RunWorkerQueueRepository queue;
    private final RunStateTxService state;
    private final PublishPipelineTxService publish;

    /** Invoked by the registration session after the previous generation's writers have exited. */
    public boolean reconcileBeforeReady(Identity worker) {
        UUID afterRunId = null;
        while (true) {
            var runs = queue.findInterruptedRuns(worker, afterRunId, PAGE_SIZE);
            for (var run : runs) {
                boolean reconciled = run.status() == RunStatus.WAITING_PUBLISH
                        ? publish.interruptOwnedPublish(run.fence())
                        : state.reconcileInterruptedOwnedExecution(run.fence(), run.status());
                if (!reconciled) {
                    return false;
                }
            }
            if (runs.size() < PAGE_SIZE) {
                return true;
            }
            afterRunId = runs.getLast().fence().runId();
        }
    }
}

package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

@Service
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedExternalGateCompletionTxService {
    private final ExternalGateExecutionRepository executionRepository;
    private final OwnedExternalGateCallbackRepository ownedCallbacks;
    private final ExternalGateExchangeJournal exchangeJournal;
    private final AfterCommitHookDispatcher hookDispatcher;

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedCallback(ExternalGateExecutionEntity execution, String route, String summary, String errorCode) {
        boolean timedOut = TransitionName.ON_TIMEOUT.equals(route) && errorCode == null;
        execution.setStatus(timedOut ? ExternalGateExecutionStatus.TIMED_OUT
                : errorCode == null ? ExternalGateExecutionStatus.RESOLVED : ExternalGateExecutionStatus.FAILED);
        execution.setRoute(errorCode == null ? route : null);
        execution.setStepSummaryJson(summary);
        execution.setErrorCode(errorCode);
        execution.setFinishedAt(ownedCallbacks.databaseNow());
        execution.setNextPollAt(null);
        execution.setNextDispatchAt(null);
        var saved = executionRepository.save(execution);
        exchangeJournal.pruneRetention(saved);
        if (errorCode == null && !timedOut) {
            hookDispatcher.dispatch(execution.getRunId(),
                    ru.hgd.sdlc.domain.webhook.WebhookEvent.EXTERNAL_GATE_RESOLVED);
        }
    }
}

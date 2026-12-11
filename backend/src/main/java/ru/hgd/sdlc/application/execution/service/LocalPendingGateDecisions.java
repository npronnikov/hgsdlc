package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RunWork;

import java.util.Optional;

@Component
record LocalPendingGateDecisions(OwnedGateInputApplier input, OwnedGateApprovalApplier approval)
        implements RunStepService.PendingGateDecisions {
    @Override
    public Optional<Boolean> applyInput(RunWork work) {
        return input.applyIfPending(work);
    }

    @Override
    public Optional<Boolean> applyApproval(RunWork work) {
        return approval.applyIfPending(work);
    }
}

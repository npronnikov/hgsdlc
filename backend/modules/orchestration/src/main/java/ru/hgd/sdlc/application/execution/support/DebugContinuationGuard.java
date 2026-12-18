package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;

public class DebugContinuationGuard {
    private final DebugContinuationRepository continuations;

    public DebugContinuationGuard(DebugContinuationRepository continuations) {
        this.continuations = continuations;
    }

    /** Git restore is complete once dispatch is pending; ordinary run work may continue. */
    public void requireNoPendingGitRestore(UUID runId) {
        if (continuations.findByRunIdAndStatusNot(runId, DebugContinuationStatus.COMMITTED).stream()
                .anyMatch(operation -> operation.getStatus() != DebugContinuationStatus.NEEDS_DISPATCH)) {
            throw new ConflictException("DEBUG_CONTINUATION_PENDING");
        }
    }
}

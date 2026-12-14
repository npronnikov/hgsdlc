package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Optional;
import java.util.UUID;

@Service
public class DebugContinuationReceipts {
    private final DebugContinuationRepository continuations;

    public DebugContinuationReceipts(DebugContinuationRepository continuations) {
        this.continuations = continuations;
    }

    public DebugContinuationEntity requireOperation(UUID runId, UUID operationId) {
        return continuations.findByIdAndRunId(operationId, runId)
                .orElseThrow(() -> new NotFoundException("Debug continuation not found: " + operationId));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public DebugContinuationEntity readOperation(UUID runId, UUID operationId) {
        return requireOperation(runId, operationId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Optional<DebugContinuationEntity> readRequest(UUID runId, String requestKey) {
        return continuations.findByRunIdAndRequestKey(runId, requestKey);
    }
}

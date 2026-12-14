package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** Completes Stop after worker writers have exited. Gate workspace observation precedes the database transaction. */
public class OwnedRunStopFinalizer {
    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final OwnedGateInputRepository inputs;
    private final Function<RunWork, Optional<StoppedInput>> observeGate;
    private final BiConsumer<RunEntity, StoppedInput> finishGate;
    private final BiConsumer<RunEntity, String> completeStop;
    private final TransactionTemplate transactions;

    public OwnedRunStopFinalizer(RunWorkerQueueRepository queue, ExecutionRunRepository runs,
            OwnedGateInputRepository inputs, Function<RunWork, Optional<StoppedInput>> observeGate,
            BiConsumer<RunEntity, StoppedInput> finishGate, BiConsumer<RunEntity, String> completeStop,
            PlatformTransactionManager transactions) {
        this.queue = queue;
        this.runs = runs;
        this.inputs = inputs;
        this.observeGate = observeGate;
        this.finishGate = finishGate;
        this.completeStop = completeStop;
        this.transactions = new TransactionTemplate(transactions);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean finishStop(RunWork work) {
        var observation = observeGate.apply(work);
        return Boolean.TRUE.equals(transactions.execute(status -> finishStop(work, observation)));
    }

    private boolean finishStop(RunWork work, Optional<StoppedInput> observation) {
        if (!queue.lockForTransition(work, RunStatus.STOPPING)) {
            return false;
        }
        var gateId = inputs.pendingGateId(work.runId());
        var run = runs.findById(work.runId()).orElseThrow(() -> new ConflictException("The stopping Run is missing"));
        if (gateId.isPresent()) {
            var captured = observation.filter(item -> gateId.get().equals(item.gateId()));
            if (captured.isEmpty()) {
                return false;
            }
            finishGate.accept(run, captured.get());
        }
        completeStop.accept(run, work.workerId());
        return true;
    }

    public record FileObservation(String workspacePath, String sha256, String status, String displayedContent) {}

    public record StoppedInput(UUID gateId, String commandId, List<FileObservation> files, String issue) {
        public StoppedInput {
            files = List.copyOf(files);
        }
    }
}

package ru.hgd.sdlc.adapters.persistence.execution.events;

import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;

/** Collects actual writer changes before commit. No business entity or projection leaves the transaction. */
public final class TransactionalRunChanges implements TransactionExecutionListener, RunChangeRecorder {
    private final RunReadRevisions revisions;
    private final RunEventPublisher publisher;

    public TransactionalRunChanges(RunReadRevisions revisions, RunEventPublisher publisher) {
        this.revisions = revisions;
        this.publisher = publisher;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable failure) {
        if (failure == null && transaction.isNewTransaction() && !transaction.isReadOnly()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new Batch());
        }
    }

    @Override
    public void beforeCommit(TransactionExecution transaction) {
        if (!transaction.isNewTransaction() || transaction.isReadOnly()) {
            return;
        }
        Batch batch = currentBatch();
        // Unlike ordinary TransactionSynchronization.beforeCommit, this callback follows all
        // synchronization beforeCompletion callbacks but precedes the database commit.
        ((DefaultTransactionStatus) transaction).flush();
        revisions.runsForGates(batch.gates).forEach(id -> record(id, RunChangeKind.GATE_CHANGED));
        revisions.runsForCycles(batch.cycles).forEach(id -> record(id, RunChangeKind.GATE_CHANGED));
        revisions.runsForExternalGateExecutions(batch.externalGateExecutions)
                .forEach(id -> record(id, RunReadSection.EXTERNAL_GATE));
        batch.sealed = true;
        Instant occurredAt = Instant.now();
        for (var entry : batch.runs.entrySet()) {
            UUID runId = entry.getKey();
            Change change = entry.getValue();
            if (change.kinds.contains(RunChangeKind.REMOVED)) {
                // A new Run created and removed in the same transaction was never visible.
                if (!change.kinds.contains(RunChangeKind.CREATED)) {
                    publish(runId, change.removedProjectId, revisions.remove(runId, change.removedProjectId),
                            EnumSet.of(RunChangeKind.REMOVED), occurredAt);
                }
            } else {
                revisions.projectId(runId).ifPresent(projectId -> revisions
                        .advance(runId, projectId, change.sections, !change.kinds.isEmpty(),
                                change.observationRecorded, change.observations)
                        .ifPresent(advanced -> {
                            if (advanced.observationChanged()) {
                                change.kinds.add(RunReadSection.PULL_REQUESTS.changeKind());
                            }
                            publish(runId, projectId, advanced.revision(), change.kinds, occurredAt);
                        }));
            }
        }
    }

    private void publish(UUID runId, UUID projectId, long revision, Set<RunChangeKind> kinds, Instant occurredAt) {
        publisher.publish(new RunChangedEvent(RunChangedEvent.SCHEMA_VERSION, runId, projectId, revision, kinds, occurredAt));
    }

    @Override
    public void record(UUID runId, RunChangeKind kind) {
        if (kind == RunChangeKind.REMOVED) {
            throw new IllegalArgumentException("Run removal requires its project identity");
        }
        Change change = currentBatch().runs.computeIfAbsent(runId, id -> new Change());
        change.kinds.add(kind);
        switch (kind) {
            case GATE_CHANGED -> change.sections.add(RunReadSection.GATE);
            case AUDIT_CHANGED -> change.sections.add(RunReadSection.AUDIT);
            default -> { }
        }
    }

    @Override
    public void record(UUID runId, RunReadSection section) {
        Change change = currentBatch().runs.computeIfAbsent(runId, id -> new Change());
        change.sections.add(section);
        change.kinds.add(section.changeKind());
    }

    @Override
    public void recordPullRequests(UUID runId, List<RunPrStateView> observations) {
        Change change = currentBatch().runs.computeIfAbsent(runId, id -> new Change());
        change.observationRecorded = true;
        change.observations = List.copyOf(observations);
    }

    @Override
    public void clearPullRequests(UUID runId) {
        Change change = currentBatch().runs.computeIfAbsent(runId, id -> new Change());
        change.observationRecorded = true;
        change.observations = null;
    }

    @Override
    public void removed(UUID runId, UUID projectId) {
        var change = currentBatch().runs.computeIfAbsent(runId, id -> new Change());
        change.kinds.add(RunChangeKind.REMOVED);
        change.removedProjectId = projectId;
    }

    public void gate(UUID gateId) {
        currentBatch().gates.add(gateId);
    }

    public void cycle(UUID cycleId) {
        currentBatch().cycles.add(cycleId);
    }

    public void externalGateExecution(UUID executionId) {
        currentBatch().externalGateExecutions.add(executionId);
    }

    private static Batch currentBatch() {
        Optional<Batch> batch = TransactionSynchronizationManager.isSynchronizationActive()
                ? TransactionSynchronizationManager.getSynchronizations().stream()
                        .filter(Batch.class::isInstance).map(Batch.class::cast).findFirst()
                : Optional.empty();
        Batch result = batch.orElseThrow(() -> new IllegalStateException("Run write outside a tracked transaction"));
        if (result.sealed) {
            throw new IllegalStateException("Run write after revision publication");
        }
        return result;
    }

    private static final class Batch implements TransactionSynchronization {
        private final TreeMap<UUID, Change> runs = new TreeMap<>();
        private final Set<UUID> gates = new HashSet<>();
        private final Set<UUID> cycles = new HashSet<>();
        private final Set<UUID> externalGateExecutions = new HashSet<>();
        private boolean sealed;
    }

    private static final class Change {
        private final EnumSet<RunChangeKind> kinds = EnumSet.noneOf(RunChangeKind.class);
        private final EnumSet<RunReadSection> sections = EnumSet.noneOf(RunReadSection.class);
        private boolean observationRecorded;
        private List<RunPrStateView> observations;
        private UUID removedProjectId;
    }
}

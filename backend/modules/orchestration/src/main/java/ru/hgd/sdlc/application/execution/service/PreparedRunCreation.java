package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Prepared inputs and a single-use persistence action. */
public record PreparedRunCreation(UUID runId, Function<Consumer<RunEntity>, RunEntity> persistence,
                                  Supplier<Consumer<RunEntity>> lockWorkerCandidates) {
    public RunEntity persist() {
        // Standalone invocation may rely on the persistence action to open its transaction.
        Consumer<RunEntity> insertRun = run -> lockWorkerCandidates.get().accept(run);
        return persistence.apply(insertRun);
    }

    /** For scheduled launches, take registry locks after the project and before the schedule. */
    public Supplier<RunEntity> persistenceWithLockedWorkers() {
        var insertRun = lockWorkerCandidates.get();
        return () -> persistence.apply(insertRun);
    }

    /** A caller linking the created Run by ID keeps the managed Run inside execution. */
    public Supplier<UUID> persistenceIdWithLockedWorkers() {
        var persist = persistenceWithLockedWorkers();
        return () -> persist.get().getId();
    }
}

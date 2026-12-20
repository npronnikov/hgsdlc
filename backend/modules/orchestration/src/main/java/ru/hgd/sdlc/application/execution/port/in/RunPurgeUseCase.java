package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

public interface RunPurgeUseCase {
    PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command);

    /** Each mutation runs with the caller's invocation fence in a separate transaction. */
    AgePurgeResult purgeExpired(Instant cutoff, UUID schedulerInvocationId, TransactionRunner transactions);

    @FunctionalInterface
    interface TransactionRunner {
        <T> T transaction(Supplier<T> operation);
    }

    /** Processed counts committed deletions across all attempts of the invocation. */
    record AgePurgeResult(long processed, long skipped, long failed, boolean incomplete) {}
}

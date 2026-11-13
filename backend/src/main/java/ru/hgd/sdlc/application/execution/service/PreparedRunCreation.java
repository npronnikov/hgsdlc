package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.execution.RunEntity;
import java.util.function.Supplier;

/** Prepared inputs. persist must be invoked once, inside the owning DB transaction. */
public record PreparedRunCreation(Supplier<RunEntity> persistence, Runnable cleanup) implements AutoCloseable {
    public RunEntity persist() {
        return persistence.get();
    }

    @Override
    public void close() {
        cleanup.run();
    }
}

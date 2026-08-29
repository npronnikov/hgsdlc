package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Serializes Git-backed workflow decisions for one run within this application instance.
 * This is deliberately a single-JVM coordination primitive; a multi-instance deployment
 * requires a database lease or distributed lock around the same workflow boundary.
 */
@Component
public class RunWorkflowLockService {
    private final ConcurrentMap<UUID, LockHolder> locks = new ConcurrentHashMap<>();

    public <T> T withLock(UUID runId, Supplier<T> action) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(action, "action");
        LockHolder holder = acquire(runId);
        try {
            return action.get();
        } finally {
            release(runId, holder);
        }
    }

    public void withLock(UUID runId, Runnable action) {
        Objects.requireNonNull(action, "action");
        withLock(runId, () -> {
            action.run();
            return null;
        });
    }

    int trackedRunCount() {
        return locks.size();
    }

    private LockHolder acquire(UUID runId) {
        LockHolder holder = locks.compute(runId, (ignored, existing) -> {
            LockHolder selected = existing == null ? new LockHolder() : existing;
            selected.references++;
            return selected;
        });
        holder.lock.lock();
        return holder;
    }

    private void release(UUID runId, LockHolder holder) {
        holder.lock.unlock();
        locks.computeIfPresent(runId, (ignored, existing) -> {
            if (existing != holder) {
                return existing;
            }
            existing.references--;
            return existing.references == 0 ? null : existing;
        });
    }

    private static final class LockHolder {
        private final ReentrantLock lock = new ReentrantLock();
        private int references;
    }
}

package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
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
    private static final Logger log = LoggerFactory.getLogger(RunWorkflowLockService.class);
    private final ConcurrentMap<UUID, LockHolder> locks = new ConcurrentHashMap<>();
    private final ThreadLocal<List<Runnable>> afterUnlockActions = new ThreadLocal<>();

    public <T> T withLock(UUID runId, Supplier<T> action) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(action, "action");
        LockHolder holder = acquire(runId);
        boolean outermost = afterUnlockActions.get() == null;
        if (outermost) {
            afterUnlockActions.set(new ArrayList<>());
        }
        try {
            return action.get();
        } finally {
            release(runId, holder);
            if (outermost) {
                List<Runnable> actions = afterUnlockActions.get();
                afterUnlockActions.remove();
                for (Runnable callback : actions) {
                    try {
                        callback.run();
                    } catch (RuntimeException ex) {
                        log.error("Action after workflow unlock failed", ex);
                    }
                }
            }
        }
    }

    /** Runs after this thread releases all nested workflow locks, or immediately if none are held. */
    public void afterUnlock(Runnable action) {
        Objects.requireNonNull(action, "action");
        List<Runnable> actions = afterUnlockActions.get();
        if (actions == null) {
            action.run();
        } else {
            actions.add(action);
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

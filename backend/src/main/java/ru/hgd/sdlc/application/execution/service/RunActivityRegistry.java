package ru.hgd.sdlc.application.execution.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class RunActivityRegistry {
    private final Map<UUID, Entry> runs = new HashMap<>();

    public Permit enterWriter(UUID runId) {
        return enter(runId, false);
    }

    public synchronized Permit enterWhenIdle(UUID runId) {
        Entry entry = runs.get(runId);
        if (entry != null && !entry.active.isEmpty()) {
            throw new RunStoppingException();
        }
        return enter(runId, false);
    }

    /** Called after durable cancellation has confirmed that this Run's writers exited. */
    public synchronized Permit enterAfterCancellation(UUID runId, BooleanSupplier stillCancelled) {
        Entry entry = runs.get(runId);
        if ((entry != null && !entry.active.isEmpty()) || !stillCancelled.getAsBoolean()) {
            throw new RunStoppingException();
        }
        if (entry != null && entry.stopping) {
            runs.remove(runId);
        }
        return enter(runId, false);
    }

    public Permit enterLaunch(UUID runId) {
        return enter(runId, true);
    }

    private synchronized Permit enter(UUID runId, boolean launch) {
        Entry entry = runs.computeIfAbsent(runId, ignored -> new Entry());
        if (entry.stopping) {
            throw new RunStoppingException();
        }
        var permit = new Permit(runId, entry, launch);
        entry.active.add(permit);
        return permit;
    }

    public synchronized Stop requestStop(UUID runId) {
        Entry entry = runs.computeIfAbsent(runId, ignored -> new Entry());
        if (!entry.stopping) {
            entry.stopping = true;
            // Keep the permits stable while interrupting. A pooled thread cannot leave a permit and
            // begin unrelated work between the ownership check and the interrupt.
            for (var permit : entry.active) {
                if (!permit.launch && permit.thread != Thread.currentThread()) {
                    permit.thread.interrupt();
                }
            }
        }
        return new Stop(entry);
    }

    private synchronized boolean await(Entry entry, Duration timeout, boolean launchesOnly) throws InterruptedException {
        long started = System.nanoTime();
        long budget = timeout.toNanos();
        while (entry.active.stream().anyMatch(permit -> !launchesOnly || permit.launch)) {
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }

    public final class Permit implements AutoCloseable {
        private final UUID runId;
        private final Entry entry;
        private final Thread thread = Thread.currentThread();
        private final boolean launch;

        private Permit(UUID runId, Entry entry, boolean launch) {
            this.runId = runId;
            this.entry = entry;
            this.launch = launch;
        }

        @Override
        public void close() {
            synchronized (RunActivityRegistry.this) {
                if (entry.active.remove(this)) {
                    if (entry.active.isEmpty() && !entry.stopping) {
                        runs.remove(runId, entry);
                    }
                    RunActivityRegistry.this.notifyAll();
                }
            }
        }
    }

    public final class Stop {
        private final Entry entry;

        private Stop(Entry entry) {
            this.entry = entry;
        }

        public boolean awaitLaunches(Duration timeout) throws InterruptedException {
            return await(entry, timeout, true);
        }

        public boolean awaitWriters(Duration timeout) throws InterruptedException {
            return await(entry, timeout, false);
        }
    }

    public static final class RunStoppingException extends IllegalStateException {
        private RunStoppingException() {
            super("Run is stopping");
        }
    }

    private static final class Entry {
        private final Set<Permit> active = new HashSet<>();
        private boolean stopping;
    }
}

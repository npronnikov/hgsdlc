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
        if ((entry != null && (!entry.active.isEmpty() || !entry.unconfirmed.isEmpty()))
                || !stillCancelled.getAsBoolean()) {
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
        if (!entry.unconfirmed.isEmpty()) {
            throw new RunStoppingException("Run is waiting for process exit confirmation");
        }
        var permit = new Permit(runId, entry, launch);
        entry.active.add(permit);
        return permit;
    }

    public synchronized void holdForUnconfirmedProcess(UUID runId, UUID launchId) {
        runs.computeIfAbsent(runId, ignored -> new Entry()).unconfirmed.add(launchId);
    }

    public synchronized void confirmProcessExit(UUID runId, UUID launchId) {
        Entry entry = runs.get(runId);
        if (entry != null && entry.unconfirmed.remove(launchId)) {
            releaseIdleEntry(runId, entry);
            notifyAll();
        }
    }

    private void releaseIdleEntry(UUID runId, Entry entry) {
        if (entry.active.isEmpty() && entry.unconfirmed.isEmpty() && !entry.stopping) {
            runs.remove(runId, entry);
        }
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
        while (entry.active.stream().anyMatch(permit -> !launchesOnly || permit.launch)
                || !launchesOnly && !entry.unconfirmed.isEmpty()) {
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
        private boolean startAuthorized;

        private Permit(UUID runId, Entry entry, boolean launch) {
            this.runId = runId;
            this.entry = entry;
            this.launch = launch;
        }

        /** Grants the single permission to send START. No I/O runs under this lock. */
        public boolean authorizeStart() {
            synchronized (RunActivityRegistry.this) {
                if (!launch || startAuthorized || entry.stopping || !entry.unconfirmed.isEmpty()
                        || !entry.active.contains(this)) {
                    return false;
                }
                startAuthorized = true;
                return true;
            }
        }

        @Override
        public void close() {
            synchronized (RunActivityRegistry.this) {
                if (entry.active.remove(this)) {
                    releaseIdleEntry(runId, entry);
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
            this("Run is stopping");
        }

        private RunStoppingException(String message) {
            super(message);
        }
    }

    private static final class Entry {
        private final Set<Permit> active = new HashSet<>();
        private final Set<UUID> unconfirmed = new HashSet<>();
        private boolean stopping;
    }
}

package ru.hgd.sdlc.application.execution.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class RunActivityRegistry {
    private final Map<UUID, Entry> runs = new HashMap<>();
    private final BooleanSupplier workerAdmission;
    private boolean draining;
    private boolean closed;

    public RunActivityRegistry() {
        this(() -> true);
    }

    /** The worker admission check must be local and nonblocking. */
    public RunActivityRegistry(BooleanSupplier workerAdmission) {
        this.workerAdmission = Objects.requireNonNull(workerAdmission, "workerAdmission");
    }

    public Permit enterWriter(UUID runId) {
        return enter(runId, false);
    }

    public synchronized Permit enterWhenIdle(UUID runId) {
        requireOpen(runId);
        Entry entry = runs.get(runId);
        if (entry != null && !entry.active.isEmpty()) {
            throw new RunStoppingException();
        }
        return enter(runId, false);
    }

    /** Called after durable cancellation has confirmed that this Run's writers exited. */
    public Permit enterAfterCancellation(UUID runId, BooleanSupplier stillCancelled) {
        Entry observed;
        synchronized (this) {
            requireOpen(runId);
            observed = runs.get(runId);
            if (observed != null && hasPending(observed, false)) {
                throw new RunStoppingException();
            }
        }
        if (!stillCancelled.getAsBoolean()) {
            throw new RunStoppingException();
        }
        synchronized (this) {
            requireOpen(runId);
            Entry current = runs.get(runId);
            if (current != observed || (current != null && hasPending(current, false))) {
                throw new RunStoppingException();
            }
            if (current != null && current.stopping) {
                runs.remove(runId);
            }
            return enter(runId, false);
        }
    }

    public Permit enterLaunch(UUID runId) {
        return enter(runId, true);
    }

    /** Excludes new writers and launches until cleanup ends, including previously stopped Runs. */
    public Permit tryBeginCleanup(UUID runId) {
        return tryBeginCleanup(runId, false);
    }

    /** The caller must confirm all pending native exits before changing the workspace. */
    public Permit tryBeginCleanupWithProcessRecovery(UUID runId) {
        return tryBeginCleanup(runId, true);
    }

    private synchronized Permit tryBeginCleanup(UUID runId, boolean recoverProcesses) {
        if (!isOpen() || draining) {
            return null;
        }
        Entry entry = runs.computeIfAbsent(runId, ignored -> new Entry());
        if (!entry.active.isEmpty() || (!recoverProcesses && !entry.unconfirmed.isEmpty())) {
            return null;
        }
        var permit = new Permit(runId, entry, false, true);
        entry.cleanup = true;
        entry.active.add(permit);
        return permit;
    }

    private synchronized Permit enter(UUID runId, boolean launch) {
        requireOpen(runId);
        Entry entry = runs.computeIfAbsent(runId, ignored -> new Entry());
        if (entry.stopping || entry.cleanup) {
            throw new RunStoppingException();
        }
        if (!entry.unconfirmed.isEmpty()) {
            throw new RunStoppingException("Run is waiting for process exit confirmation");
        }
        var permit = new Permit(runId, entry, launch, false);
        entry.active.add(permit);
        return permit;
    }

    public synchronized void holdForUnconfirmedProcess(UUID runId, UUID launchId) {
        runs.computeIfAbsent(runId, ignored -> new Entry()).unconfirmed.add(launchId);
    }

    public synchronized boolean hasUnconfirmedProcesses(UUID runId) {
        Entry entry = runs.get(runId);
        return entry != null && !entry.unconfirmed.isEmpty();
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

    public Stop requestStop(UUID runId) {
        Entry entry;
        List<Permit> interrupted = List.of();
        synchronized (this) {
            entry = runs.computeIfAbsent(runId, ignored -> new Entry());
            if (!entry.stopping) {
                entry.stopping = true;
                interrupted = activeWriters(entry);
            }
        }
        interrupted.forEach(Permit::interruptWriter);
        return new Stop(entry);
    }

    /** Stops new work while keeping permits and nested operations of already admitted writers valid. */
    public synchronized void beginDrain() {
        draining = true;
    }

    public synchronized boolean admitsNewWork() {
        return !draining && isOpen();
    }

    public synchronized boolean admitsTaskProgress(UUID runId) {
        var entry = runs.get(runId);
        return admitsNewWork() && (entry == null || !entry.stopping && entry.unconfirmed.isEmpty());
    }

    public synchronized boolean isAdmissionClosed() {
        return !isOpen();
    }

    public void closeAdmission() {
        List<Permit> interrupted;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            interrupted = runs.values().stream().flatMap(entry -> activeWriters(entry).stream()).toList();
        }
        interrupted.forEach(Permit::interruptWriter);
    }

    public boolean awaitWorkerLaunches(Duration timeout) throws InterruptedException {
        return await(timeout, () -> runs.values().stream().anyMatch(entry -> hasPending(entry, true)));
    }

    public boolean awaitWorkerWriters(Duration timeout) throws InterruptedException {
        return await(timeout, () -> runs.values().stream().anyMatch(entry -> hasPending(entry, false)));
    }

    private boolean isOpen() {
        return !closed && workerAdmission.getAsBoolean();
    }

    private void requireOpen(UUID runId) {
        if (!isOpen() || draining && !hasAdmittedWriter(runId)) {
            throw new RunStoppingException("Worker admission is closed");
        }
    }

    private boolean hasAdmittedWriter(UUID runId) {
        Entry entry = runs.get(runId);
        Thread caller = Thread.currentThread();
        return entry != null && entry.active.stream().anyMatch(permit -> !permit.launch && permit.thread == caller);
    }

    private static List<Permit> activeWriters(Entry entry) {
        return entry.active.stream().filter(permit -> !permit.launch).toList();
    }

    private static boolean hasPending(Entry entry, boolean launchesOnly) {
        return entry.active.stream().anyMatch(permit -> !launchesOnly || permit.launch)
                || (!launchesOnly && !entry.unconfirmed.isEmpty());
    }

    private synchronized boolean await(Duration timeout, BooleanSupplier hasPending) throws InterruptedException {
        long started = System.nanoTime();
        long budget = timeout.toNanos();
        while (hasPending.getAsBoolean()) {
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
        private final boolean cleanup;
        private boolean startAuthorized;
        private boolean permitClosed;

        private Permit(UUID runId, Entry entry, boolean launch, boolean cleanup) {
            this.runId = runId;
            this.entry = entry;
            this.launch = launch;
            this.cleanup = cleanup;
        }

        /** Grants the single permission to send START. No I/O runs under this lock. */
        public boolean authorizeStart() {
            synchronized (RunActivityRegistry.this) {
                if (!isOpen() || !launch || startAuthorized || entry.stopping || !entry.unconfirmed.isEmpty()
                        || !entry.active.contains(this)) {
                    return false;
                }
                startAuthorized = true;
                return true;
            }
        }

        private synchronized void interruptWriter() {
            // Close and interrupt are ordered for this permit so a pooled thread cannot
            // begin unrelated work between the check and interruption.
            if (!permitClosed && thread != Thread.currentThread()) {
                thread.interrupt();
            }
        }

        @Override
        public void close() {
            synchronized (this) {
                permitClosed = true;
            }
            synchronized (RunActivityRegistry.this) {
                if (entry.active.remove(this)) {
                    if (cleanup) {
                        entry.cleanup = false;
                    }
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
            return await(timeout, () -> hasPending(entry, true));
        }

        public boolean awaitWriters(Duration timeout) throws InterruptedException {
            return await(timeout, () -> hasPending(entry, false));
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
        private boolean cleanup;
    }
}

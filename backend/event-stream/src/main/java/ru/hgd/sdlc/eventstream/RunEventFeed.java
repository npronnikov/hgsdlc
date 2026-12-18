package ru.hgd.sdlc.eventstream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Coalesces committed notifications and serializes delivery to replica-local projection handlers. */
public final class RunEventFeed implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RunEventFeed.class);

    public record State(boolean ready, long generation) {}

    public record Batch(long generation, List<RunChangedEvent> changes) {
        public Batch {
            changes = List.copyOf(changes);
        }
    }

    public interface Sink {
        void onChanges(Batch batch);
        void onResync(ResyncReason reason, State state);
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    public record Diagnostics(boolean ready, long generation, int queuedRunCount, long received,
                              long coalesced, long overflows, long resyncs, long projectionFailures) {}

    private final Object monitor = new Object();
    private final int queueCapacity;
    private final int batchSize;
    private final Map<UUID, RunChangedEvent> pending = new LinkedHashMap<>();
    private final List<Sink> sinks = new CopyOnWriteArrayList<>();
    private final Thread worker;
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong coalesced = new AtomicLong();
    private final AtomicLong overflows = new AtomicLong();
    private final AtomicLong resyncs = new AtomicLong();
    private final AtomicLong projectionFailures = new AtomicLong();
    private volatile State state;
    private volatile boolean closed;
    private ResyncReason pendingResync;

    public RunEventFeed(boolean initiallyReady, int queueCapacity, int batchSize) {
        if (queueCapacity < 1 || batchSize < 1 || batchSize > queueCapacity) {
            throw new IllegalArgumentException("Run event queue and batch limits must be positive and ordered");
        }
        this.queueCapacity = queueCapacity;
        this.batchSize = batchSize;
        state = new State(initiallyReady, initiallyReady ? 1 : 0);
        worker = Thread.ofPlatform().daemon().name("run-event-dispatcher").start(this::drain);
    }

    public State state() {
        return state;
    }

    public Subscription subscribe(Sink sink) {
        Objects.requireNonNull(sink);
        synchronized (monitor) {
            if (closed) {
                throw new IllegalStateException("Run event feed is closed");
            }
            sinks.add(sink);
        }
        return () -> sinks.remove(sink);
    }

    /** Called from AFTER_COMMIT or the PostgreSQL receiver. Never performs projection queries or socket writes. */
    public void accept(RunChangedEvent change) {
        Objects.requireNonNull(change);
        received.incrementAndGet();
        synchronized (monitor) {
            if (closed || !state.ready() || sinks.isEmpty()) {
                return;
            }
            var existing = pending.get(change.runId());
            if (existing != null) {
                coalesced.incrementAndGet();
                if (change.revision() >= existing.revision()) {
                    pending.put(change.runId(), combine(existing, change));
                }
                return;
            }
            if (pending.size() >= queueCapacity) {
                overflows.incrementAndGet();
                invalidateLocked(ResyncReason.QUEUE_OVERFLOW, state.ready());
                return;
            }
            pending.put(change.runId(), change);
            monitor.notifyAll();
        }
    }

    /** Marks LISTEN registration completed, after which snapshots may safely open again. */
    public void transportReady() {
        synchronized (monitor) {
            if (!closed && !state.ready()) {
                invalidateLocked(ResyncReason.LISTENER_RECONNECTED, true);
            }
        }
    }

    public void transportLost() {
        synchronized (monitor) {
            if (!closed && state.ready()) {
                invalidateLocked(ResyncReason.TRANSPORT_ERROR, false);
            }
        }
    }

    /** Invalidates active snapshots and queued deltas after an unbounded or uncertain loss. */
    public void invalidate(ResyncReason reason) {
        Objects.requireNonNull(reason);
        synchronized (monitor) {
            if (!closed) {
                invalidateLocked(reason, state.ready());
            }
        }
    }

    /** Records a projection failure when the reader can resync only its affected subscribers. */
    public void recordProjectionFailure() {
        projectionFailures.incrementAndGet();
    }

    private void invalidateLocked(ResyncReason reason, boolean ready) {
        state = new State(ready, state.generation() + 1);
        pending.clear();
        pendingResync = reason;
        resyncs.incrementAndGet();
        monitor.notifyAll();
    }

    private static RunChangedEvent combine(RunChangedEvent older, RunChangedEvent latest) {
        var kinds = EnumSet.noneOf(RunChangeKind.class);
        kinds.addAll(older.changes());
        kinds.addAll(latest.changes());
        if (latest.changes().contains(RunChangeKind.REMOVED)) {
            kinds = EnumSet.of(RunChangeKind.REMOVED);
        }
        return new RunChangedEvent(latest.schemaVersion(), latest.runId(), latest.projectId(), latest.revision(),
                kinds, latest.occurredAt());
    }

    private void drain() {
        while (!closed) {
            Delivery delivery;
            try {
                delivery = take();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                break;
            }
            if (delivery == null) {
                break;
            }
            for (var sink : sinks) {
                try {
                    if (delivery.resync() != null) {
                        sink.onResync(delivery.resync(), delivery.state());
                    } else if (state.generation() == delivery.state().generation()) {
                        sink.onChanges(new Batch(delivery.state().generation(), delivery.changes()));
                    }
                } catch (RuntimeException failure) {
                    log.warn("Run event handler failed", failure);
                    if (delivery.resync() == null) {
                        recordProjectionFailure();
                        invalidate(ResyncReason.PROJECTION_FAILED);
                    }
                }
            }
        }
    }

    private Delivery take() throws InterruptedException {
        synchronized (monitor) {
            while (!closed && pendingResync == null && pending.isEmpty()) {
                monitor.wait();
            }
            if (closed) {
                return null;
            }
            if (pendingResync != null) {
                var reason = pendingResync;
                pendingResync = null;
                return new Delivery(state, reason, List.of());
            }
            var changes = new ArrayList<RunChangedEvent>(Math.min(batchSize, pending.size()));
            var iterator = pending.values().iterator();
            while (iterator.hasNext() && changes.size() < batchSize) {
                changes.add(iterator.next());
                iterator.remove();
            }
            return new Delivery(state, null, changes);
        }
    }

    public Diagnostics diagnostics() {
        synchronized (monitor) {
            return new Diagnostics(state.ready(), state.generation(), pending.size(), received.get(), coalesced.get(),
                    overflows.get(), resyncs.get(), projectionFailures.get());
        }
    }

    @Override
    public void close() {
        synchronized (monitor) {
            closed = true;
            pending.clear();
            sinks.clear();
            monitor.notifyAll();
        }
        worker.interrupt();
    }

    private record Delivery(State state, ResyncReason resync, List<RunChangedEvent> changes) {}
}

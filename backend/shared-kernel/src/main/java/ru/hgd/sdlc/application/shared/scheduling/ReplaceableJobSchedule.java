package ru.hgd.sdlc.application.shared.scheduling;

import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Consumer;
import java.util.function.Function;

public final class ReplaceableJobSchedule<K, V> implements AutoCloseable {
    private final Consumer<V> handler;
    private final boolean skipOverlapping;
    private Registration<K, V> active;
    private boolean running;
    private boolean closed;

    public ReplaceableJobSchedule(Consumer<V> handler, boolean skipOverlapping) {
        this.handler = handler;
        this.skipOverlapping = skipOverlapping;
    }

    // The scheduler must enqueue the callback asynchronously. The callback takes the same lock
    // so a first tick can only be admitted after the new registration has been published.
    public synchronized boolean replace(K key, V value, Function<Runnable, ScheduledFuture<?>> schedule) {
        if (closed) {
            return false;
        }
        var previous = active;
        if (previous != null && Objects.equals(previous.key(), key)) {
            if (Objects.equals(previous.value(), value)) {
                return false;
            }
            active = new Registration<>(previous.token(), key, value, previous.future());
            return true;
        }
        var token = new Object();
        var future = schedule.apply(() -> run(token));
        if (future == null) {
            throw new IllegalStateException("Scheduler returned no future for the next execution");
        }
        active = new Registration<>(token, key, value, future);
        if (previous != null) {
            previous.future().cancel(false);
        }
        return true;
    }

    public synchronized K activeKey() {
        return active == null ? null : active.key();
    }

    public synchronized V activeValue() {
        return active == null ? null : active.value();
    }

    @Override
    public synchronized void close() {
        closed = true;
        var previous = active;
        active = null;
        if (previous != null) {
            previous.future().cancel(false);
        }
    }

    private void run(Object token) {
        V value;
        synchronized (this) {
            if (active == null || active.token() != token || running) {
                return;
            }
            running = skipOverlapping;
            value = active.value();
        }
        try {
            handler.accept(value);
        } finally {
            if (skipOverlapping) {
                synchronized (this) {
                    running = false;
                }
            }
        }
    }

    private record Registration<K, V>(Object token, K key, V value, ScheduledFuture<?> future) { }
}

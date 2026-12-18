package ru.hgd.sdlc.eventstream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;

import java.util.ArrayDeque;

/** Delivers compact proposal identities off the PostgreSQL listener thread using the existing assistant wire events. */
public final class AssistantNotificationFeed implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AssistantNotificationFeed.class);

    public record Diagnostics(int queuedNotifications, long overflows, long projectionFailures, long resyncs) {}

    private final AssistantEventBus bus;
    private final AssistantProposalService proposals;
    private final int capacity;
    private final ArrayDeque<AssistantChangedEvent> pending = new ArrayDeque<>();
    private final Thread worker;
    private volatile long generation;
    private boolean disconnectPending;
    private boolean closed;
    private long overflows;
    private long projectionFailures;
    private long resyncs;

    public AssistantNotificationFeed(AssistantEventBus bus, AssistantProposalService proposals, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Assistant notification queue capacity must be positive");
        }
        this.bus = bus;
        this.proposals = proposals;
        this.capacity = capacity;
        worker = Thread.ofPlatform().daemon().name("assistant-event-dispatcher").start(this::drain);
    }

    public synchronized void accept(AssistantChangedEvent event) {
        if (closed || !bus.hasSubscribers(event.ownerUserId())) {
            return;
        }
        if (pending.size() >= capacity) {
            overflows++;
            invalidate();
            return;
        }
        pending.addLast(event);
        notifyAll();
    }

    /** The established client contract reconnects and reads the pending proposals after a lost event. */
    public synchronized void invalidate() {
        if (!closed) {
            generation++;
            pending.clear();
            disconnectPending = true;
            resyncs++;
            notifyAll();
        }
    }

    private void drain() {
        while (true) {
            Delivery item;
            try {
                item = take();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            if (item == null) {
                return;
            }
            if (item.event() == null) {
                bus.disconnectAll();
                continue;
            }
            if (item.generation() != generation || !bus.hasSubscribers(item.event().ownerUserId())) {
                continue;
            }
            try {
                proposals.eventFor(item.event()).ifPresent(event -> {
                    if (item.generation() == generation) {
                        bus.publish(item.event().ownerUserId(), event);
                    }
                });
            } catch (RuntimeException failure) {
                log.warn("Assistant event projection failed", failure);
                synchronized (this) {
                    projectionFailures++;
                    invalidate();
                }
            }
        }
    }

    private synchronized Delivery take() throws InterruptedException {
        while (!closed && !disconnectPending && pending.isEmpty()) {
            wait();
        }
        if (closed) {
            return null;
        }
        if (disconnectPending) {
            disconnectPending = false;
            return new Delivery(generation, null);
        }
        return new Delivery(generation, pending.removeFirst());
    }

    public synchronized Diagnostics diagnostics() {
        return new Diagnostics(pending.size(), overflows, projectionFailures, resyncs);
    }

    @Override
    public synchronized void close() {
        closed = true;
        generation++;
        pending.clear();
        notifyAll();
        worker.interrupt();
    }

    private record Delivery(long generation, AssistantChangedEvent event) {}
}

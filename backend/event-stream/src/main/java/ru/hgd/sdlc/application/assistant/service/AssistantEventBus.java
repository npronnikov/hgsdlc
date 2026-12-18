package ru.hgd.sdlc.application.assistant.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;
import ru.hgd.sdlc.application.assistant.port.out.AssistantLocalEventSink;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

// FEAT-1: in-process fan-out of assistant events to the owner's live SSE subscriptions.
public class AssistantEventBus implements AssistantLocalEventSink {
    private static final Logger log = LoggerFactory.getLogger(AssistantEventBus.class);

    /** One SSE frame: typed event (frame name = wireName) + pre-serialized JSON data. */
    public record Event(AssistantEventType type, String json) {}

    private record Subscriber(Consumer<Event> listener, Runnable disconnect) {}

    private final Map<UUID, CopyOnWriteArrayList<Subscriber>> subscribers = new ConcurrentHashMap<>();

    /** Returns the unsubscribe handle. */
    public Runnable subscribe(UUID userId, Consumer<Event> listener) {
        return subscribe(userId, listener, () -> {});
    }

    /** A lost cluster notification closes affected streams, so clients reload their established pending-proposal snapshot. */
    public Runnable subscribe(UUID userId, Consumer<Event> listener, Runnable disconnect) {
        var subscriber = new Subscriber(listener, disconnect);
        subscribers.compute(userId, (id, current) -> {
            var list = current == null ? new CopyOnWriteArrayList<Subscriber>() : current;
            list.add(subscriber);
            return list;
        });
        return () -> unsubscribe(userId, subscriber);
    }

    private void unsubscribe(UUID userId, Subscriber subscriber) {
        subscribers.computeIfPresent(userId, (id, list) -> {
            list.remove(subscriber);
            return list.isEmpty() ? null : list;
        });
    }

    public boolean hasSubscribers(UUID userId) {
        var list = subscribers.get(userId);
        return list != null && !list.isEmpty();
    }

    @Override
    public void publish(UUID userId, AssistantWireEvent wire) {
        publish(userId, new Event(wire.type(), wire.json()));
    }

    public void publish(UUID userId, Event event) {
        var list = subscribers.get(userId);
        if (list == null) {
            return;
        }
        // Iteration runs over a snapshot, so removing mid-loop is safe.
        for (var subscriber : list) {
            try {
                subscriber.listener().accept(event);
            } catch (RuntimeException ex) {
                log.debug("assistant event subscriber failed, dropping: {}", ex.getClass().getSimpleName());
                unsubscribe(userId, subscriber);
                disconnect(subscriber);
            }
        }
    }

    public void disconnectAll() {
        for (UUID userId : subscribers.keySet()) {
            var removed = new ArrayList<Subscriber>();
            subscribers.computeIfPresent(userId, (id, list) -> {
                removed.addAll(list);
                return null;
            });
            removed.forEach(this::disconnect);
        }
    }

    private void disconnect(Subscriber subscriber) {
        try {
            subscriber.disconnect().run();
        } catch (RuntimeException failure) {
            log.debug("assistant event disconnect failed ({})", failure.getClass().getSimpleName());
        }
    }
}

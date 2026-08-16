package ru.hgd.sdlc.application.assistant.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

// FEAT-1: in-process fan-out of assistant events to the owner's live SSE subscriptions.
@Slf4j
@Component
public class AssistantEventBus {

    /** One SSE frame: typed event (frame name = wireName) + pre-serialized JSON data. */
    public record Event(AssistantEventType type, String json) {}

    private final Map<UUID, CopyOnWriteArrayList<Consumer<Event>>> subscribers = new ConcurrentHashMap<>();

    /** Returns the unsubscribe handle. */
    public Runnable subscribe(UUID userId, Consumer<Event> subscriber) {
        CopyOnWriteArrayList<Consumer<Event>> list = subscribers.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
        list.add(subscriber);
        return () -> {
            list.remove(subscriber);
            if (list.isEmpty()) {
                subscribers.remove(userId, list);
            }
        };
    }

    public void publish(UUID userId, Event event) {
        CopyOnWriteArrayList<Consumer<Event>> list = subscribers.get(userId);
        if (list == null) {
            return;
        }
        // Iteration runs over a snapshot, so removing mid-loop is safe.
        for (Consumer<Event> subscriber : list) {
            try {
                subscriber.accept(event);
            } catch (RuntimeException ex) {
                // Dead socket: drop the subscription; its own heartbeat/latch still cleans up controller-side.
                log.debug("assistant event subscriber failed, dropping: {}", ex.toString());
                list.remove(subscriber);
            }
        }
    }
}

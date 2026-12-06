package ru.hgd.sdlc.lab.runtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class WorkerTestControls {
    public enum Point {
        WAKE, HEARTBEAT, BEFORE_WORKSPACE, BEFORE_READY, AFTER_ACP_SPAWN, AFTER_COMMAND_SPAWN, BEFORE_GATE_APPLY, BEFORE_REWORK_EXECUTION, BEFORE_ATTEMPT, BEFORE_PROMPT, AFTER_PROMPT,
        AFTER_INPUT_WRITE, AFTER_PUSH, AFTER_EXTERNAL_TRIGGER, BEFORE_EXTERNAL_CALLBACK,
        SETTINGS_NOTIFY, SETTINGS_APPLY, SETTINGS_APPLIED, OPERATION_RESERVED, AFTER_OPERATION_COMMIT
    }

    private record Barrier(CountDownLatch release, AtomicReference<UUID> runId) {
        Barrier() { this(new CountDownLatch(1), new AtomicReference<>()); }
    }

    private final Map<Point, Barrier> barriers = new ConcurrentHashMap<>();
    private final boolean enabled;

    public WorkerTestControls(@Value("${lab.worker.test-controls:false}") boolean enabled) {
        this.enabled = enabled;
    }

    void arm(Point point) {
        requireEnabled();
        if (barriers.putIfAbsent(point, new Barrier()) != null) throw new ConflictException("Barrier already armed");
    }

    void release(Point point) {
        requireEnabled();
        Barrier barrier = barriers.remove(point);
        if (barrier != null) barrier.release().countDown();
    }

    Map<String, Object> status(Point point) {
        requireEnabled();
        Barrier barrier = barriers.get(point);
        UUID runId = barrier == null ? null : barrier.runId().get();
        if (runId != null) return Map.of("status", "REACHED", "run_id", runId);
        return Map.of("status", barrier == null ? "OFF" : "ARMED");
    }

    boolean disabled(Point point, UUID runId) {
        Barrier barrier = barriers.get(point);
        if (barrier == null) return false;
        barrier.runId().compareAndSet(null, runId);
        return true;
    }

    public void hit(Point point, UUID runId) {
        Barrier barrier = barriers.get(point);
        if (barrier == null || !barrier.runId().compareAndSet(null, runId)) return;
        try {
            if (!barrier.release().await(60, TimeUnit.SECONDS)) barriers.remove(point, barrier);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new ConflictException("Local worker task was stopped");
        }
    }

    void requireEnabled() {
        if (!enabled) throw new NotFoundException("Test controls are disabled");
    }
}

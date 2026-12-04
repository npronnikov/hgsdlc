package ru.hgd.sdlc.worker.infrastructure;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.domain.LabException;

@Component
public class LabBarriersAdapter implements ExecutionCheckpointPort {
    public record Reached(UUID runId, Instant at) {}

    private static final class Barrier {
        private final CountDownLatch released = new CountDownLatch(1);
        private final AtomicReference<Reached> reached = new AtomicReference<>();
    }

    private final Map<Point, Barrier> armed = new ConcurrentHashMap<>();

    public void arm(Point point) {
        if (armed.putIfAbsent(point, new Barrier()) != null) {
            throw LabException.conflict("Barrier already armed");
        }
    }

    public Map<String, Object> status(Point point) {
        Barrier barrier = armed.get(point);
        if (barrier == null) return Map.of("status", "OFF");
        Reached reached = barrier.reached.get();
        return reached == null ? Map.of("status", "ARMED") : Map.of("status", "REACHED", "reached", reached);
    }

    public void release(Point point) {
        Barrier barrier = armed.remove(point);
        if (barrier != null) barrier.released.countDown();
    }

    @Override
    public void hit(Point point, UUID runId) throws InterruptedException {
        Barrier barrier = armed.get(point);
        if (barrier != null && barrier.reached.compareAndSet(null, new Reached(runId, Instant.now()))) {
            // Bound waits when the control process disappears.
            if (!barrier.released.await(Duration.ofMinutes(3).toMillis(), TimeUnit.MILLISECONDS)) {
                armed.remove(point, barrier);
            }
        }
    }
}

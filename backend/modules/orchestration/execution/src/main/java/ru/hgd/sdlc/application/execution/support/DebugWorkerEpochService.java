package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Tracks jobs from submission through completion; an old job keeps its original epoch. */
@Service
public class DebugWorkerEpochService {
    private final ExecutionRunRepository runs;
    private final ConcurrentHashMap<UUID, AtomicInteger> queuedOrRunning = new ConcurrentHashMap<>();

    public DebugWorkerEpochService(ExecutionRunRepository runs) {
        this.runs = runs;
    }

    public long currentEpoch(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId))
                .getDebugContinuationEpoch();
    }

    public void register(UUID runId) {
        queuedOrRunning.compute(runId, (ignored, count) -> {
            if (count == null) return new AtomicInteger(1);
            count.incrementAndGet();
            return count;
        });
    }

    public void complete(UUID runId) {
        queuedOrRunning.computeIfPresent(runId, (ignored, count) -> count.decrementAndGet() == 0 ? null : count);
    }

    public boolean isQuiescent(UUID runId) {
        AtomicInteger count = queuedOrRunning.get(runId);
        return count == null || count.get() == 0;
    }

    public boolean isCurrent(UUID runId, long epoch) {
        return currentEpoch(runId) == epoch;
    }
}

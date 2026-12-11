package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

/** Bounded admission into the shared executor, including queued and non-ACP work. */
@Component
@RequiredArgsConstructor
public class BenchmarkWorkDispatcher {
    private final TaskExecutor taskExecutor;
    private final AcpProcessSettings settings;
    private final Map<UUID, Boolean> submitted = new HashMap<>();

    public boolean submit(UUID key, boolean judge, Runnable task) {
        synchronized (submitted) {
            int limit = settings.getAcpCapacityLimits().benchmark();
            if (limit == 0 || submitted.containsKey(key)) return false;
            long candidates = submitted.values().stream().filter(value -> !value).count();
            // Keep one admission place for a ready judge even while candidate work is busy.
            if (submitted.size() >= limit + 1 || (!judge && candidates >= limit)) return false;
            submitted.put(key, judge);
        }
        try {
            taskExecutor.execute(() -> {
                try { task.run(); }
                finally { synchronized (submitted) { submitted.remove(key); } }
            });
            return true;
        } catch (RuntimeException ex) {
            synchronized (submitted) { submitted.remove(key); }
            if (ex instanceof RejectedExecutionException) return false;
            throw ex;
        }
    }
}

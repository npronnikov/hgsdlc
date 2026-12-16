package ru.hgd.sdlc.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.settings.ExecutionSettingsChangedEvent;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

final class WorkerSettingsPolling implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerSettingsPolling.class);

    private final Runnable refresh;
    private final Map<String, Runnable> timerRefreshes;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("owned-worker-settings").factory());
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    WorkerSettingsPolling(Runnable refresh, Map<String, Runnable> timerRefreshes) {
        this.refresh = refresh;
        this.timerRefreshes = Map.copyOf(timerRefreshes);
    }

    @TransactionalEventListener
    void refreshAfterCommit(ExecutionSettingsChangedEvent event) {
        requestRefresh();
    }

    void requestRefresh() {
        if (refreshQueued.compareAndSet(false, true)) {
            try {
                executor.execute(() -> {
                    refreshQueued.set(false);
                    refresh("execution", refresh);
                    timerRefreshes.forEach(this::refresh);
                });
            } catch (RejectedExecutionException stopped) {
                refreshQueued.set(false);
                if (!executor.isShutdown()) {
                    throw stopped;
                }
            }
        }
    }

    private void refresh(String name, Runnable listener) {
        try {
            listener.run();
        } catch (RuntimeException failure) {
            log.warn("Worker settings refresh deferred for {} ({})", name, failure.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}

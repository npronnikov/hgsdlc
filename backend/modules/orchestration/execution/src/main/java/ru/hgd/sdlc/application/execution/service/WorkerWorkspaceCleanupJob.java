package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.execution.event.WorkspaceCleanupQueued;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Serializes scheduled maintenance and coalesces signals to drain the durable queue. */
public final class WorkerWorkspaceCleanupJob implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkerWorkspaceCleanupJob.class);

    private final Supplier<Identity> localIdentity;
    private final Runnable queue;
    private final Runnable retention;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("workspace-cleanup").factory());
    private boolean running;
    private boolean queueRequested;
    private boolean retentionRequested;

    public WorkerWorkspaceCleanupJob(Supplier<Identity> localIdentity, Runnable queue, Runnable retention) {
        this.localIdentity = localIdentity;
        this.queue = queue;
        this.retention = retention;
    }

    public void scheduled() {
        request(true);
    }

    public boolean wake(Identity target) {
        return target.equals(localIdentity.get()) && request(false);
    }

    @TransactionalEventListener
    public void wakeAfterCommit(WorkspaceCleanupQueued event) {
        var local = localIdentity.get();
        if (local != null && event.workerIds().contains(local.workerId())) {
            wake(local);
        }
    }

    private synchronized boolean request(boolean runRetention) {
        if (executor.isShutdown()) {
            return false;
        }
        queueRequested = true;
        retentionRequested |= runRetention;
        if (!running) {
            running = true;
            executor.execute(this::drain);
        }
        return true;
    }

    private void drain() {
        while (true) {
            boolean runRetention;
            synchronized (this) {
                if (!queueRequested || executor.isShutdown()) {
                    running = false;
                    return;
                }
                queueRequested = false;
                runRetention = retentionRequested;
                retentionRequested = false;
            }
            run("queue", queue);
            if (runRetention && !Thread.currentThread().isInterrupted()) {
                run("retention", retention);
            }
        }
    }

    private void run(String phase, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            log.warn("workspace_cleanup_failed phase={}", phase, failure);
        }
    }

    @Override
    public synchronized void close() {
        executor.shutdownNow();
    }
}

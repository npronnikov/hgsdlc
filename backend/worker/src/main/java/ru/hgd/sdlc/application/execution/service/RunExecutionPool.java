package ru.hgd.sdlc.application.execution.service;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A worker-owned resource: the dispatcher reserves places before submitting tasks. */
public final class RunExecutionPool implements AutoCloseable {
    private final ThreadPoolExecutor tasks;
    private final ExecutorService scanner = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("owned-run-queue-", 0).factory());
    private volatile Runnable capacityChanged = () -> {};

    public RunExecutionPool(int initialSize) {
        // A newly reserved task may be handed off while the preceding callback is returning.
        // The dispatcher bounds admitted tasks, so entries beyond that capacity stay in the DB.
        tasks = new ThreadPoolExecutor(initialSize, initialSize, 0, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().name("owned-run-", 0).factory());
    }

    public Executor tasks() {
        return tasks;
    }

    public Executor scanner() {
        return scanner;
    }

    public int capacity() {
        return tasks.getCorePoolSize();
    }

    public void onCapacityChanged(Runnable callback) {
        capacityChanged = callback;
    }

    public synchronized void resize(int size) {
        if (size > tasks.getMaximumPoolSize()) {
            tasks.setMaximumPoolSize(size);
        }
        tasks.setCorePoolSize(size);
        tasks.setMaximumPoolSize(size);
        capacityChanged.run();
    }

    @Override
    public void close() {
        scanner.shutdownNow();
        tasks.shutdownNow();
    }
}

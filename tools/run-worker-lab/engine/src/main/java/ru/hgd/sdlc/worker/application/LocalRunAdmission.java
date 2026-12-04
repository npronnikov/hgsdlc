package ru.hgd.sdlc.worker.application;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class LocalRunAdmission {
    public static final class Slot {
        private Thread thread;
        private boolean stopped;

        synchronized void enter() {
            thread = Thread.currentThread();
        }

        synchronized void leave() {
            thread = null;
        }

        public synchronized void check() throws InterruptedException {
            if (stopped || Thread.currentThread().isInterrupted()) throw new InterruptedException("Run stopped");
        }

        synchronized void stop() {
            if (stopped) return;
            stopped = true;
            if (thread != null) thread.interrupt();
        }
    }

    @FunctionalInterface
    public interface Task { boolean execute(Slot slot); }

    private final Map<UUID, Slot> admitted = new HashMap<>();
    private final ThreadPoolExecutor executor;
    private final int capacity;
    private boolean closed;

    public LocalRunAdmission(@Value("${lab.capacity}") int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("Capacity cannot be negative");
        this.capacity = capacity;
        int threads = Math.max(1, capacity);
        executor = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(threads), Thread.ofPlatform().name("lab-run-", 0).factory());
    }

    public synchronized void submit(UUID id, Task task, Runnable afterRelease) {
        if (closed || admitted.size() >= capacity || admitted.containsKey(id)) return;
        Slot slot = new Slot();
        admitted.put(id, slot);
        try {
            executor.execute(() -> {
                boolean again;
                slot.enter();
                try {
                    again = task.execute(slot);
                } finally {
                    slot.leave();
                    Thread.interrupted();
                    release(id);
                }
                if (again) afterRelease.run();
            });
        } catch (RejectedExecutionException refused) {
            release(id);
        }
    }

    public synchronized boolean signal(UUID id) {
        Slot slot = admitted.get(id);
        if (slot == null) return false;
        slot.stop();
        return true;
    }

    public synchronized int occupied() { return admitted.size(); }

    private synchronized void release(UUID id) { admitted.remove(id); }

    public void shutdown() {
        synchronized (this) {
            closed = true;
            admitted.values().forEach(Slot::stop);
            executor.shutdown();
        }
        try {
            if (!executor.awaitTermination(25, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Local Run writers did not drain");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }
}

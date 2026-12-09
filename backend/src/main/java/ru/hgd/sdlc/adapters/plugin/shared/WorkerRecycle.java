package ru.hgd.sdlc.adapters.plugin.shared;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

/** An irreversible local worker fence with a bounded best-effort drain. */
public final class WorkerRecycle {
    static final String STOP_UNCONFIRMED = "STOP_UNCONFIRMED";
    static final String SUPERVISOR_EXIT_UNCONFIRMED = "SUPERVISOR_EXIT_UNCONFIRMED";
    private static final Logger log = LoggerFactory.getLogger(WorkerRecycle.class);
    private static final int FATAL_EXIT_STATUS = 70;
    private static final Duration DEFAULT_DEADLINE = Duration.ofSeconds(15);

    private final long timeoutNanos;
    private final IntConsumer halt;
    private final AtomicBoolean quarantined = new AtomicBoolean();
    private final AtomicBoolean notificationStarted = new AtomicBoolean();
    private final AtomicReference<Runnable> notification = new AtomicReference<>();
    private volatile boolean watchdogArmed;
    private String reasonCode;

    public WorkerRecycle() {
        this(DEFAULT_DEADLINE, status -> Runtime.getRuntime().halt(status));
    }

    public WorkerRecycle(Duration timeout, IntConsumer halt) {
        this.timeoutNanos = timeout.toNanos();
        if (timeoutNanos <= 0) {
            throw new IllegalArgumentException("Worker recycle deadline must be positive");
        }
        this.halt = Objects.requireNonNull(halt, "halt");
    }

    public boolean isQuarantined() {
        return quarantined.get();
    }

    public void quarantine(String reason) {
        if (!quarantined.compareAndSet(false, true)) {
            return;
        }
        long started = System.nanoTime();
        reasonCode = switch (reason == null ? "" : reason) {
            case SUPERVISOR_EXIT_UNCONFIRMED, STOP_UNCONFIRMED -> reason;
            default -> "WORKER_EXECUTION_UNCONFIRMED";
        };
        Thread.ofPlatform().daemon().name("worker-recycle-watchdog").start(() -> haltOnDeadline(started));
        watchdogArmed = true;
        notifyIfArmed();
    }

    public void onQuarantine(Runnable callback) {
        if (!notification.compareAndSet(null, Objects.requireNonNull(callback, "callback"))) {
            throw new IllegalStateException("Worker quarantine notification is already installed");
        }
        notifyIfArmed();
    }

    private void notifyIfArmed() {
        Runnable callback = notification.get();
        if (watchdogArmed && callback != null && notificationStarted.compareAndSet(false, true)) {
            Thread.ofPlatform().daemon().name("worker-recycle-drain").start(() -> {
                log.error("worker_recycle_requested reason={}", reasonCode);
                try {
                    callback.run();
                } catch (RuntimeException failure) {
                    log.warn("worker_recycle_drain_failed error_type={}", failure.getClass().getSimpleName());
                }
            });
        }
    }

    private void haltOnDeadline(long started) {
        long remaining;
        while ((remaining = timeoutNanos - (System.nanoTime() - started)) > 0) {
            try {
                TimeUnit.NANOSECONDS.sleep(remaining);
            } catch (InterruptedException ignored) {
                // A notification or interrupt cannot cancel fatal recycle.
            }
        }
        halt.accept(FATAL_EXIT_STATUS);
    }
}

package ru.hgd.sdlc.application.settings;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class CatalogOperations {
    private static final Logger log = LoggerFactory.getLogger(CatalogOperations.class);
    private static final Duration TTL = Duration.ofSeconds(120);
    private final CatalogOperationLeaseStore store;
    private final ThreadLocal<Lease> local = new ThreadLocal<>();
    private final ScheduledExecutorService renewals = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "catalog-lease-renewal");
        thread.setDaemon(true);
        return thread;
    });

    public CatalogOperations(CatalogOperationLeaseStore store) {
        this.store = store;
    }

    public Optional<Lease> tryAcquire(Kind kind) {
        if (local.get() != null) {
            throw new IllegalStateException("Catalog operation already acquired by this thread");
        }
        return store.tryAcquire(kind, TTL).map(token -> {
            Lease lease = new Lease(token);
            local.set(lease);
            try {
                lease.renewal = renewals.scheduleWithFixedDelay(lease::renew, 20, 20, TimeUnit.SECONDS);
                return lease;
            } catch (RuntimeException failure) {
                lease.close();
                throw failure;
            }
        });
    }

    public void lockCurrent() {
        Lease lease = requireCurrent();
        lease.requireLive();
        store.lockCurrent(lease.token());
    }

    public void checkCurrent() {
        Lease lease = local.get();
        if (lease != null) {
            lease.check();
        }
    }

    public void lockForMutation() {
        if (local.get() == null) {
            store.lockForMutation();
        } else {
            lockCurrent();
        }
    }

    private Lease requireCurrent() {
        Lease lease = local.get();
        if (lease == null) {
            throw new IllegalStateException("No catalog operation is active");
        }
        return lease;
    }

    @PreDestroy
    void stop() {
        renewals.shutdownNow();
    }

    public final class Lease implements AutoCloseable {
        private final UUID token;
        private final Thread owner = Thread.currentThread();
        private volatile boolean lost;
        private volatile boolean closed;
        private ScheduledFuture<?> renewal;

        private Lease(UUID token) {
            this.token = token;
        }

        public UUID token() {
            return token;
        }

        public void check() {
            requireLive();
            if (!store.isCurrent(token)) {
                lost = true;
                throw new ConflictException("Catalog operation lease was lost");
            }
        }

        private void requireLive() {
            if (lost || closed) {
                throw new ConflictException("Catalog operation lease was lost");
            }
        }

        private void renew() {
            try {
                if (store.renew(token, TTL)) {
                    return;
                }
            } catch (RuntimeException failure) {
                log.warn("Could not renew catalog operation {}", token, failure);
            }
            synchronized (this) {
                if (!closed) {
                    lost = true;
                    owner.interrupt();
                }
            }
        }

        @Override
        public void close() {
            synchronized (this) {
                closed = true;
                if (renewal != null) {
                    renewal.cancel(false);
                }
            }
            local.remove();
            // A lease lost during I/O interrupts the operation only. Do not retain that
            // interrupt when the request worker thread returns to its pool.
            if (lost && Thread.currentThread() == owner) {
                Thread.interrupted();
            }
            try {
                store.release(token);
            } catch (RuntimeException failure) {
                log.warn("Could not release catalog operation {}", token, failure);
            }
        }
    }
}

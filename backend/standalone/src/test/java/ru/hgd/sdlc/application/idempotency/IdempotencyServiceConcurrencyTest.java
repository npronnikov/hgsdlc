package ru.hgd.sdlc.application.idempotency;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class IdempotencyServiceConcurrencyTest {

    @Autowired
    private IdempotencyService idempotencyService;

    @Test
    void concurrentSameKeyExecutesSupplierOnceAndLoserGetsInProgressConflict() throws Exception {
        String key = UUID.randomUUID().toString();
        CountDownLatch supplierEntered = new CountDownLatch(1);
        CountDownLatch releaseSupplier = new CountDownLatch(1);
        AtomicInteger supplierExecutions = new AtomicInteger();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<String> winner = executor.submit(() -> idempotencyService.execute(
                    key, "test-scope", "request-hash", String.class, () -> {
                        supplierExecutions.incrementAndGet();
                        supplierEntered.countDown();
                        await(releaseSupplier);
                        return "winner-result";
                    }));
            Assertions.assertTrue(supplierEntered.await(10, TimeUnit.SECONDS), "winner supplier must start");

            ConflictException inProgress = Assertions.assertThrows(ConflictException.class,
                    () -> idempotencyService.execute(
                            key, "test-scope", "request-hash", String.class,
                            () -> "loser-result-" + supplierExecutions.incrementAndGet()));
            Assertions.assertEquals("Idempotency key is already in progress", inProgress.getMessage());

            releaseSupplier.countDown();
            Assertions.assertEquals("winner-result", winner.get(10, TimeUnit.SECONDS));
            Assertions.assertEquals(1, supplierExecutions.get());

            Assertions.assertEquals("winner-result", idempotencyService.execute(
                    key, "test-scope", "request-hash", String.class,
                    () -> "replayed-result-" + supplierExecutions.incrementAndGet()));
            Assertions.assertEquals(1, supplierExecutions.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failedSupplierReleasesKeyForRetry() {
        String key = UUID.randomUUID().toString();

        Assertions.assertThrows(IllegalStateException.class, () -> idempotencyService.execute(
                key, "test-scope", "request-hash", String.class,
                () -> { throw new IllegalStateException("supplier failed"); }));

        Assertions.assertEquals("retry-result", idempotencyService.execute(
                key, "test-scope", "request-hash", String.class, () -> "retry-result"));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}

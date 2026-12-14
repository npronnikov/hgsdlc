package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerRecycleTest {
    @Test
    void watchdogHaltsExactlyOnceEvenWhenQuarantineCallbackStalls() throws Exception {
        var halted = new CountDownLatch(1);
        var callbackStarted = new CountDownLatch(1);
        var releaseCallback = new CountDownLatch(1);
        var callbackCount = new AtomicInteger();
        var haltCount = new AtomicInteger();
        var status = new AtomicInteger();
        var recycle = new WorkerRecycle(Duration.ofMillis(150), exitCode -> {
            status.set(exitCode);
            haltCount.incrementAndGet();
            halted.countDown();
        });
        recycle.onQuarantine(() -> {
            callbackCount.incrementAndGet();
            callbackStarted.countDown();
            try {
                releaseCallback.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });

        try (var starters = Executors.newFixedThreadPool(2)) {
            try {
                var one = starters.submit(() -> recycle.quarantine("first"));
                var two = starters.submit(() -> recycle.quarantine("second"));
                one.get(1, TimeUnit.SECONDS);
                two.get(1, TimeUnit.SECONDS);
                assertTrue(recycle.isQuarantined());
                assertTrue(callbackStarted.await(1, TimeUnit.SECONDS));
                assertTrue(halted.await(2, TimeUnit.SECONDS));
                assertEquals(70, status.get());
                assertEquals(1, haltCount.get());
                assertEquals(1, callbackCount.get());
            } finally {
                releaseCallback.countDown();
            }
        }
    }

    @Test
    void callbackInstalledAfterQuarantineStillReceivesTheNotification() throws Exception {
        var halted = new CountDownLatch(1);
        var notified = new CountDownLatch(1);
        var recycle = new WorkerRecycle(Duration.ofMillis(50), ignored -> halted.countDown());

        recycle.quarantine("before assembly");
        recycle.onQuarantine(notified::countDown);

        assertTrue(recycle.isQuarantined());
        assertTrue(notified.await(2, TimeUnit.SECONDS));
        assertTrue(halted.await(2, TimeUnit.SECONDS));
    }
}

package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunActivityRegistryQuarantineTest {
    @Test
    void fatalFlagClosesPermitsAndStartAuthorizationBeforeCleanupCallback() {
        var ready = new AtomicBoolean(true);
        var registry = new RunActivityRegistry(ready::get);
        UUID first = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        try (var launch = registry.enterLaunch(first)) {
            ready.set(false);
            assertFalse(launch.authorizeStart());
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterWriter(another));
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterLaunch(another));
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterWhenIdle(another));
            assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> registry.enterAfterCancellation(another, () -> true));
        }
    }

    @Test
    void gracefulDrainAdmitsOnlyNestedOperationsOfExistingWriters() throws Exception {
        var registry = new RunActivityRegistry();
        UUID run = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        try (var writer = registry.enterWriter(run); var launch = registry.enterLaunch(run);
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            registry.beginDrain();
            assertFalse(registry.isAdmissionClosed());
            assertTrue(launch.authorizeStart());
            try (var nested = registry.enterLaunch(run)) {
                assertTrue(nested.authorizeStart());
            }
            assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterWriter(another));
            executor.submit(() -> assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> registry.enterWriter(run))).get(2, TimeUnit.SECONDS);
            assertFalse(registry.awaitWorkerWriters(Duration.ZERO));
        }
        assertTrue(registry.awaitWorkerWriters(Duration.ZERO));
        assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterWriter(run));
    }

    @Test
    void workerDrainInterruptsWritersAndSeparatelyWaitsForLaunchesAndAllWriters() throws Exception {
        var registry = new RunActivityRegistry();
        UUID first = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = executor.submit(() -> {
                try (var permit = registry.enterWriter(another)) {
                    entered.countDown();
                    try {
                        finish.await();
                    } catch (InterruptedException closed) {
                        interrupted.countDown();
                        finish.await();
                    }
                }
                return null;
            });
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                try (var launch = registry.enterLaunch(first)) {
                    registry.closeAdmission();
                    assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                    assertFalse(launch.authorizeStart());
                    assertFalse(registry.awaitWorkerLaunches(Duration.ZERO));
                    assertFalse(registry.awaitWorkerWriters(Duration.ZERO));
                }
                assertTrue(registry.awaitWorkerLaunches(Duration.ZERO));
                assertFalse(registry.awaitWorkerWriters(Duration.ZERO));
            } finally {
                finish.countDown();
            }
            writer.get(2, TimeUnit.SECONDS);
        }
        assertTrue(registry.awaitWorkerWriters(Duration.ZERO));
        assertThrows(RunActivityRegistry.RunStoppingException.class, () -> registry.enterLaunch(another));
    }

    @Test
    void callbackCheckingDurableCancellationDoesNotHoldAdmissionLock() throws Exception {
        var registry = new RunActivityRegistry();
        UUID run = UUID.randomUUID();
        registry.requestStop(run);
        var lookupStarted = new CountDownLatch(1);
        var completeLookup = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var attempted = executor.submit(() -> assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> registry.enterAfterCancellation(run, () -> {
                        lookupStarted.countDown();
                        try {
                            return completeLookup.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    })));
            try {
                assertTrue(lookupStarted.await(2, TimeUnit.SECONDS));
                executor.submit(registry::closeAdmission).get(1, TimeUnit.SECONDS);
            } finally {
                completeLookup.countDown();
            }
            attempted.get(2, TimeUnit.SECONDS);
        }
    }
}

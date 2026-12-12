package ru.hgd.sdlc.application.execution.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RunWorkflowLockServiceTest {

    private final RunWorkflowLockService lockService = new RunWorkflowLockService();

    @Test
    void sameRunIsSerializedAndHolderIsRemovedAfterWaitersFinish() throws Exception {
        UUID runId = UUID.randomUUID();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);

        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> lockService.withLock(runId, () -> {
            firstEntered.countDown();
            await(releaseFirst);
        }));
        assertTrue(firstEntered.await(2, TimeUnit.SECONDS));

        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> lockService.withLock(runId, () -> {
            secondEntered.countDown();
        }));
        assertFalse(secondEntered.await(150, TimeUnit.MILLISECONDS));

        releaseFirst.countDown();
        first.get(2, TimeUnit.SECONDS);
        second.get(2, TimeUnit.SECONDS);
        assertEquals(0, lockService.trackedRunCount());
    }

    @Test
    void unrelatedRunCanProceedWhileAnotherRunIsHeld() throws Exception {
        UUID heldRunId = UUID.randomUUID();
        UUID unrelatedRunId = UUID.randomUUID();
        CountDownLatch heldEntered = new CountDownLatch(1);
        CountDownLatch releaseHeld = new CountDownLatch(1);
        CountDownLatch unrelatedEntered = new CountDownLatch(1);

        CompletableFuture<Void> held = CompletableFuture.runAsync(() -> lockService.withLock(heldRunId, () -> {
            heldEntered.countDown();
            await(releaseHeld);
        }));
        assertTrue(heldEntered.await(2, TimeUnit.SECONDS));

        CompletableFuture<Void> unrelated = CompletableFuture.runAsync(
                () -> lockService.withLock(unrelatedRunId, unrelatedEntered::countDown)
        );
        assertTrue(unrelatedEntered.await(2, TimeUnit.SECONDS));
        unrelated.get(2, TimeUnit.SECONDS);

        releaseHeld.countDown();
        held.get(2, TimeUnit.SECONDS);
        assertEquals(0, lockService.trackedRunCount());
    }

    @Test
    void failureReleasesAndRemovesHolderSoRetryCanRun() {
        UUID runId = UUID.randomUUID();

        assertThrows(IllegalStateException.class, () -> lockService.withLock(runId, () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(0, lockService.trackedRunCount());

        assertEquals("retried", lockService.withLock(runId, () -> "retried"));
        assertEquals(0, lockService.trackedRunCount());
    }

    @Test
    void callbacksWaitForAllNestedLocksAndPreserveOrder() throws Exception {
        UUID firstRun = UUID.randomUUID();
        UUID secondRun = UUID.randomUUID();
        var observed = new java.util.ArrayList<String>();
        lockService.withLock(firstRun, () -> {
            lockService.afterUnlock(() -> observed.add("first"));
            lockService.withLock(firstRun, () -> lockService.withLock(secondRun, () -> {
                lockService.afterUnlock(() -> {
                    try {
                        String result = CompletableFuture.supplyAsync(() -> lockService.withLock(firstRun, () ->
                                lockService.withLock(secondRun, () -> "both unlocked"))).get(2, TimeUnit.SECONDS);
                        observed.add(result);
                    } catch (Exception ex) {
                        throw new AssertionError(ex);
                    }
                });
            }));
            assertTrue(observed.isEmpty());
        });
        assertEquals(java.util.List.of("first", "both unlocked"), observed);
        assertEquals(0, lockService.trackedRunCount());
        lockService.afterUnlock(() -> observed.add("immediate"));
        assertEquals("immediate", observed.getLast());
    }

    @Test
    void failureStillDeliversCommittedCallbacksAndDoesNotLeakScope() {
        var observed = new java.util.ArrayList<String>();
        assertThrows(IllegalStateException.class, () -> lockService.withLock(UUID.randomUUID(), () -> {
            lockService.afterUnlock(() -> { throw new IllegalArgumentException("callback failure"); });
            lockService.afterUnlock(() -> observed.add("committed"));
            throw new IllegalStateException("later workflow failure");
        }));
        lockService.afterUnlock(() -> observed.add("outside"));
        assertEquals(java.util.List.of("committed", "outside"), observed);
        assertEquals(0, lockService.trackedRunCount());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(2, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}

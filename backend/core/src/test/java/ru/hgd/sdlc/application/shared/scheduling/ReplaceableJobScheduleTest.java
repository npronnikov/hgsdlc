package ru.hgd.sdlc.application.shared.scheduling;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ReplaceableJobScheduleTest {
    @Test
    void rejectedOrAbsentRegistrationPreservesTheCurrentCallbackUntilTheSameUpdateSucceeds() {
        var calls = new ArrayList<Integer>();
        var schedule = new ReplaceableJobSchedule<String, Integer>(calls::add, false);
        var original = new AtomicReference<Runnable>();
        var replacement = new AtomicReference<Runnable>();
        var originalFuture = mock(ScheduledFuture.class);

        schedule.replace("original", 1, task -> {
            original.set(task);
            return originalFuture;
        });
        assertThatThrownBy(() -> schedule.replace("new", 2, task -> { throw new RejectedExecutionException(); }))
                .isInstanceOf(RejectedExecutionException.class);
        assertThatThrownBy(() -> schedule.replace("new", 2, task -> null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(schedule.activeKey()).isEqualTo("original");
        verify(originalFuture, never()).cancel(false);
        original.get().run();

        assertThat(schedule.replace("new", 2, task -> {
            replacement.set(task);
            return mock(ScheduledFuture.class);
        })).isTrue();
        verify(originalFuture).cancel(false);
        original.get().run();
        replacement.get().run();
        assertThat(calls).containsExactly(1, 2);

        assertThat(schedule.replace("new", 3, task -> { throw new AssertionError("Unexpected registration"); })).isTrue();
        assertThat(schedule.replace("new", 3, task -> { throw new AssertionError("Unexpected registration"); })).isFalse();
        replacement.get().run();
        assertThat(calls).containsExactly(1, 2, 3);
    }

    @Test
    void firstCallbackWaitsForPublicationAndUsesTheNewSettings() throws Exception {
        var calls = new ArrayList<Integer>();
        var schedule = new ReplaceableJobSchedule<String, Integer>(calls::add, true);
        var callbackStarted = new CountDownLatch(1);
        var callbackFinished = new CountDownLatch(1);
        var callbackThread = new AtomicReference<Thread>();
        try (var executor = Executors.newSingleThreadExecutor()) {
            schedule.replace("new", 2, task -> {
                executor.submit(() -> {
                    callbackThread.set(Thread.currentThread());
                    callbackStarted.countDown();
                    task.run();
                    callbackFinished.countDown();
                });
                awaitLatch(callbackStarted);
                await().atMost(Duration.ofSeconds(5)).until(() ->
                        callbackThread.get().getState() == Thread.State.BLOCKED || callbackFinished.getCount() == 0);
                assertThat(callbackFinished.getCount()).isOne();
                return mock(ScheduledFuture.class);
            });
            awaitLatch(callbackFinished);
            assertThat(calls).containsExactly(2);
        }
    }

    @Test
    void admittedCallbackCanFinishWhileTheReplacementSkipsAnOverlappingTick() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var calls = new ArrayList<Integer>();
        var original = new AtomicReference<Runnable>();
        var replacement = new AtomicReference<Runnable>();
        var schedule = new ReplaceableJobSchedule<String, Integer>(value -> {
            if (value == 1) {
                firstStarted.countDown();
                awaitLatch(releaseFirst);
            }
            calls.add(value);
        }, true);
        schedule.replace("original", 1, task -> {
            original.set(task);
            return mock(ScheduledFuture.class);
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(original.get());
            try {
                awaitLatch(firstStarted);
                schedule.replace("new", 2, task -> {
                    replacement.set(task);
                    return mock(ScheduledFuture.class);
                });
                original.get().run();
                replacement.get().run();
                assertThat(calls).isEmpty();
            } finally {
                releaseFirst.countDown();
            }
            first.get(5, TimeUnit.SECONDS);
            replacement.get().run();
            assertThat(calls).containsExactly(1, 2);
        }
    }

    @Test
    void closeCancelsAnInProgressReplacementAndRejectsLateCallsAndUpdates() throws Exception {
        var scheduleStarted = new CountDownLatch(1);
        var closeRequested = new CountDownLatch(1);
        var releaseSchedule = new CountDownLatch(1);
        var calls = new ArrayList<Integer>();
        var schedule = new ReplaceableJobSchedule<String, Integer>(calls::add, true);
        var callback = new AtomicReference<Runnable>();
        var future = mock(ScheduledFuture.class);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var replacing = executor.submit(() -> schedule.replace("new", 2, task -> {
                callback.set(task);
                scheduleStarted.countDown();
                awaitLatch(releaseSchedule);
                return future;
            }));
            try {
                awaitLatch(scheduleStarted);
                var closing = executor.submit(() -> {
                    closeRequested.countDown();
                    schedule.close();
                });
                awaitLatch(closeRequested);
                releaseSchedule.countDown();
                assertThat(replacing.get(5, TimeUnit.SECONDS)).isTrue();
                closing.get(5, TimeUnit.SECONDS);
            } finally {
                releaseSchedule.countDown();
            }
        }
        verify(future).cancel(false);
        assertThat(schedule.activeKey()).isNull();
        callback.get().run();
        assertThat(calls).isEmpty();
        assertThat(schedule.replace("later", 3, task -> { throw new AssertionError("Unexpected registration"); })).isFalse();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(stopped);
        }
    }
}

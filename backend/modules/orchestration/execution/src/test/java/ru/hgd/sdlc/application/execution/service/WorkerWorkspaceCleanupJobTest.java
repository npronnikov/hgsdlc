package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerWorkspaceCleanupJobTest {
    @Test
    void wakesAndScheduledPollsDuringADrainCoalesce() throws InterruptedException {
        var local = new Identity("worker-0", UUID.randomUUID());
        var entered = new CountDownLatch(1);
        var finishFirstPass = new CountDownLatch(1);
        var secondPass = new CountDownLatch(1);
        var passes = new AtomicInteger();
        try (var job = new WorkerWorkspaceCleanupJob(() -> local, () -> {
            if (passes.incrementAndGet() == 1) {
                entered.countDown();
                waitFor(finishFirstPass);
            } else {
                secondPass.countDown();
            }
        })) {
            assertThat(job.wake(new Identity(local.workerId(), UUID.randomUUID()))).isFalse();
            assertThat(job.wake(local)).isTrue();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(job.wake(local)).isTrue();
            assertThat(job.wake(local)).isTrue();
            job.scheduled();
            assertThat(passes).hasValue(1);
            finishFirstPass.countDown();

            assertThat(secondPass.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(passes).hasValue(2);
        }
    }

    private void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Cleanup test did not release the first pass");
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}

package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BenchmarkWorkDispatcherTest {
    @Test
    void boundsQueuedCandidateWorkAndKeepsRoomForAJudgeWithoutDuplicateSubmission() {
        AcpProcessSettings settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        List<Runnable> queue = new ArrayList<>();
        BenchmarkWorkDispatcher work = new BenchmarkWorkDispatcher(queue::add, settings);
        UUID candidate = UUID.randomUUID();
        assertTrue(work.submit(candidate, false, () -> {}));
        assertFalse(work.submit(candidate, false, () -> fail("duplicate")));
        assertFalse(work.submit(UUID.randomUUID(), false, () -> {}));
        assertTrue(work.submit(UUID.randomUUID(), true, () -> {}));
        assertFalse(work.submit(UUID.randomUUID(), true, () -> {}));
        assertEquals(2, queue.size());
        queue.removeFirst().run();
        assertTrue(work.submit(candidate, false, () -> {}));
    }

    @Test
    void rejectionAndWorkerFailureReleaseAdmissionAndAllowRetry() {
        AcpProcessSettings settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        AtomicBoolean reject = new AtomicBoolean(true);
        List<Runnable> queue = new ArrayList<>();
        TaskExecutor executor = task -> { if (reject.get()) throw new RejectedExecutionException(); queue.add(task); };
        BenchmarkWorkDispatcher work = new BenchmarkWorkDispatcher(executor, settings);
        UUID key = UUID.randomUUID();
        assertFalse(work.submit(key, true, () -> {}));
        reject.set(false);
        assertTrue(work.submit(key, true, () -> { throw new IllegalStateException(); }));
        assertThrows(IllegalStateException.class, () -> queue.removeFirst().run());
        assertTrue(work.submit(key, true, () -> {}));
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 0));
        assertFalse(work.submit(UUID.randomUUID(), true, () -> {}));
    }
}

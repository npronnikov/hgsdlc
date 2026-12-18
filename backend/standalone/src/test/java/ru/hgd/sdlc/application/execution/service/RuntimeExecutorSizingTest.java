package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import ru.hgd.sdlc.bootstrap.RuntimeSupportConfiguration;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.settings.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeExecutorSizingTest {
    @Test
    void managedWorkerResizesTheRunPoolAndKeepsMvcSeparate() {
        AcpProcessSettings settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(20, 2, 6));
        var mvc = new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        new RuntimeSupportConfiguration().runtimeExecutorCustomizer().customize(mvc);
        mvc.initialize();
        try (var runs = new RunExecutionPool(8)) {
            var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory(
                    java.util.Map.of("mvc", mvc, "runs", runs));
            var sizing = new RuntimeExecutorSizing(beans.getBeanProvider(
                    org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class),
                    beans.getBeanProvider(RunExecutionPool.class), settings);
            sizing.onReady();
            assertEquals(24, runs.capacity());
            assertEquals(24, mvc.getCorePoolSize());
            sizing.onSettingsUpdated(new RuntimeSettingsUpdatedEvent(false, new AcpCapacityLimits(4, 2, 1)));
            assertEquals(8, runs.capacity());
            assertEquals(8, mvc.getCorePoolSize());
        } finally {
            mvc.shutdown();
        }
    }

    @Test
    @Timeout(15)
    void twentyBlockingTasksStartWithoutFillingQueueAndShrinkDoesNotInterruptWorkers() throws Exception {
        AcpProcessSettings settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(20, 2, 6));
        var executor = new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        new RuntimeSupportConfiguration().runtimeExecutorCustomizer().customize(executor);
        executor.initialize();
        CountDownLatch started = new CountDownLatch(20), release = new CountDownLatch(1), finished = new CountDownLatch(20);
        AtomicBoolean interrupted = new AtomicBoolean();
        try {
            var sizing = new RuntimeExecutorSizing(executor, settings);
            sizing.onReady();
            assertEquals(24, executor.getCorePoolSize());
            assertEquals(24, executor.getMaxPoolSize());
            for (int i = 0; i < 20; i++) executor.execute(() -> {
                started.countDown();
                try { release.await(); }
                catch (InterruptedException ex) { interrupted.set(true); }
                finally { finished.countDown(); }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals(0, executor.getThreadPoolExecutor().getQueue().size());
            when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
            sizing.onSettingsUpdated(new RuntimeSettingsUpdatedEvent(false, new AcpCapacityLimits(4, 2, 1)));
            assertEquals(8, executor.getCorePoolSize());
            assertEquals(8, executor.getMaxPoolSize());
            assertEquals(20, finished.getCount());
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertFalse(interrupted.get());
        } finally { release.countDown(); executor.shutdown(); }
    }
}

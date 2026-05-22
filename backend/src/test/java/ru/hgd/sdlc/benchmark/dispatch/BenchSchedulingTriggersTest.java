package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.application.benchmark.suite.BenchCellFinalizerService;
import ru.hgd.sdlc.application.benchmark.suite.BenchDispatchJob;
import ru.hgd.sdlc.application.benchmark.suite.BenchSchedulingTriggers;

class BenchSchedulingTriggersTest {
    @Test
    void benchmarkSchedulingIsEnabledByDefault() {
        contextRunner().run(context -> Assertions.assertTrue(
                context.containsBean("benchSchedulingTriggers")));
    }

    @Test
    void benchmarkSchedulingCanBeDisabled() {
        contextRunner()
                .withPropertyValues("bench.scheduler.enabled=false")
                .run(context -> Assertions.assertFalse(
                        context.containsBean("benchSchedulingTriggers")));
    }

    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withBean(BenchDispatchJob.class, () -> Mockito.mock(BenchDispatchJob.class))
                .withBean(BenchCellFinalizerService.class, () -> Mockito.mock(BenchCellFinalizerService.class))
                .withUserConfiguration(BenchSchedulingTriggers.class);
    }
}

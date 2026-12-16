package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.worker.WorkerSystemJobs;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class WorkerSystemJobsTest {
    @Test
    void pairedJobsUseOneTimerEachAndRunBothStepsAfterFailures() {
        var candidates = mock(OwnedBenchmarkDispatcher.class);
        var gates = mock(OwnedBenchmarkGateDispatch.class);
        var judge = mock(OwnedBenchmarkJudge.class);
        var reports = mock(WorkerBenchmarkReportTimer.class);
        var runs = mock(RunPrStateService.class);
        var publications = mock(PublicationPrPollService.class);
        doThrow(new IllegalStateException("test dispatch failure")).when(candidates).tick();
        doThrow(new IllegalStateException("test judge failure")).when(judge).tick();
        doThrow(new IllegalStateException("test Run PR poll failure")).when(runs).pollAwaitingMergeRuns();

        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("short delays", Map.of(
                    "benchmark.dispatch-interval-ms", "20", "benchmark.dispatch-initial-delay-ms", "50",
                    "benchmark.judge-interval-ms", "20", "benchmark.judge-initial-delay-ms", "50",
                    "runtime.pr-queue.interval-ms", "20", "runtime.pr-queue.initial-delay-ms", "50")));
            context.register(SchedulingConfiguration.class, WorkerSystemJobs.class);
            context.registerBean(JobRegistry.class, () -> new JobRegistry(context));
            var beans = context.getBeanFactory();
            beans.registerSingleton("candidates", candidates);
            beans.registerSingleton("gates", gates);
            beans.registerSingleton("judge", judge);
            beans.registerSingleton("reports", reports);
            beans.registerSingleton("runs", runs);
            beans.registerSingleton("publications", publications);
            context.refresh();

            assertThat(context.getBean(JobRegistry.class).registrations())
                    .extracting(registration -> registration.job().name())
                    .containsExactlyInAnyOrder("benchmark-dispatch", "benchmark-judge", "pr-queue");
            long waitMillis = TimeUnit.SECONDS.toMillis(5);
            verify(gates, timeout(waitMillis).atLeast(2)).tick();
            verify(reports, timeout(waitMillis).atLeast(2)).publish();
            verify(publications, timeout(waitMillis).atLeast(2)).pollPrMergeStatus();
        }
    }

    @EnableScheduling
    static class SchedulingConfiguration {
    }
}

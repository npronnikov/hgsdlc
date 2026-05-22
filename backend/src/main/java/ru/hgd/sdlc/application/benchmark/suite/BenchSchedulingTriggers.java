package ru.hgd.sdlc.application.benchmark.suite;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        prefix = "bench.scheduler",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class BenchSchedulingTriggers {
    private final BenchDispatchJob dispatchJob;
    private final BenchCellFinalizerService finalizerService;

    public BenchSchedulingTriggers(
            BenchDispatchJob dispatchJob,
            BenchCellFinalizerService finalizerService
    ) {
        this.dispatchJob = dispatchJob;
        this.finalizerService = finalizerService;
    }

    @Scheduled(
            fixedDelayString = "${bench.scheduler.dispatch-interval-ms:30000}",
            initialDelayString = "${bench.scheduler.dispatch-initial-delay-ms:15000}"
    )
    public void dispatchBenchCells() {
        dispatchJob.dispatchBenchCells();
    }

    @Scheduled(
            fixedDelayString = "${bench.scheduler.finalize-interval-ms:10000}",
            initialDelayString = "${bench.scheduler.finalize-initial-delay-ms:12000}"
    )
    public void finalizeBenchCells() {
        finalizerService.finalizePass();
    }
}

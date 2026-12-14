package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceCleanupService;
import ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeService;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Import({BenchmarkDispatcher.class, BenchmarkEvidenceCleanupService.class,
        BenchmarkJudgeService.class, BenchmarkReportService.class})
class HistoricalBenchmarkConfiguration {
    @Configuration(proxyBeanMethods = false)
    @Conditional({WorkerExecutionMode.PreviousSchema.class, RuntimeRole.class})
    @Import(BenchmarkEvidenceService.class)
    static class EvidenceCollection {
    }
}

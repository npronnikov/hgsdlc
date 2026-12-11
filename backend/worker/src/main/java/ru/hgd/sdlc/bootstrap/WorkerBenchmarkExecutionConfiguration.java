package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeExecution;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeResources;
import ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCheckout;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository;

@Import({BenchmarkJudgeExecution.class, BenchmarkJudgeResources.class, BenchmarkWorkDispatcher.class,
        OwnedBenchmarkJudgeRepository.class, OwnedBenchmarkJudge.class, OwnedBenchmarkEvidenceService.class,
        OwnedBenchmarkCheckout.class, OwnedBenchmarkDispatchRepository.class, OwnedBenchmarkDispatcher.class})
public class WorkerBenchmarkExecutionConfiguration {
}

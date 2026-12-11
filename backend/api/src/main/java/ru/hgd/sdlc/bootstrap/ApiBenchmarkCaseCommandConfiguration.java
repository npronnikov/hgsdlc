package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkCaseCommandController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeRetry;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCaseStop;

@Import({BenchmarkCaseCommandController.class, BenchmarkJudgeRetry.class, OwnedBenchmarkCaseStop.class})
public class ApiBenchmarkCaseCommandConfiguration {
}

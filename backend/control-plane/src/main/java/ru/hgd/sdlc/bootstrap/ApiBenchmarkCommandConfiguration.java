package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkCommandController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeRetry;
import ru.hgd.sdlc.application.benchmark.BenchmarkRecommendationDecision;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCaseStop;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Conditional({ApiAuthConfiguration.PublicHttpRole.class, WorkerExecutionMode.V2Schema.class})
@Import({BenchmarkCommandController.class, BenchmarkJudgeRetry.class, OwnedBenchmarkCaseStop.class,
        BenchmarkRecommendationDecision.class})
public class ApiBenchmarkCommandConfiguration {
}

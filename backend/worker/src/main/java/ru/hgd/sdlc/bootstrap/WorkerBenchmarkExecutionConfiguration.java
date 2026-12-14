package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;

@Import({BenchmarkRunQueries.class, WorkerBenchmarkRuntimeConfiguration.class})
public class WorkerBenchmarkExecutionConfiguration {
}

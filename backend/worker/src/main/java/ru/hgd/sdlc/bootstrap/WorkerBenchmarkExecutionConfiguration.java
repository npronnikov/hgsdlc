package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;

@Import({WorkerBenchmarkRuntimeConfiguration.class, WorkerBenchmarkExecutionConfiguration.WorkerReads.class})
public class WorkerBenchmarkExecutionConfiguration {
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
    @Import(BenchmarkRunQueries.class)
    static class WorkerReads {
    }
}

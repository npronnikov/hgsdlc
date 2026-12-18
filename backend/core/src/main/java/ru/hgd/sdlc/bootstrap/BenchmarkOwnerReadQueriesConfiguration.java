package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnershipAdapter;
import ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceCleanupQueueAdapter;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkShutdownAdmission;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;

@Configuration(proxyBeanMethods = false)
@Import({BenchmarkCaseOwnershipAdapter.class, BenchmarkEvidenceCleanupQueueAdapter.class, BenchmarkJudgeLogLookup.class, BenchmarkSourceAccess.class})
public class BenchmarkOwnerReadQueriesConfiguration {
    @Bean
    BenchmarkShutdownAdmission benchmarkShutdownAdmission(WorkerRegistryRepository registry) {
        return registry::lockOperatorShutdown;
    }
}

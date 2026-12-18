package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnershipAdapter;
import ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceCleanupQueueAdapter;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkShutdownAdmission;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;

@Configuration(proxyBeanMethods = false)
@Import({BenchmarkSourceOwnerAccess.class, BenchmarkCaseOwnershipAdapter.class, BenchmarkEvidenceCleanupQueueAdapter.class, BenchmarkJudgeLogLookup.class, BenchmarkSourceAccess.class})
public class BenchmarkOwnerReadQueriesConfiguration {
    @Bean
    BenchmarkShutdownAdmission benchmarkShutdownAdmission(BenchmarkSourceOwnerAccess access) {
        return access::lockOperatorShutdown;
    }
}

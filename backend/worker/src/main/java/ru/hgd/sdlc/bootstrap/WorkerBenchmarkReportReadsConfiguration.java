package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

/** Production Worker has report queries; only the explicitly selected rollback timer has publication. */
@Conditional(WorkerBenchmarkReportReadsConfiguration.NoLegacyTimers.class)
@Import(BenchmarkReportQueries.class)
class WorkerBenchmarkReportReadsConfiguration {
    static final class NoLegacyTimers implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !SystemJobs.legacyTimers(context.getEnvironment());
        }
    }
}

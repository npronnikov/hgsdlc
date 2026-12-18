package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Conditional({WorkerExecutionMode.V2Schema.class, RuntimeRole.class, SystemJobs.LegacyTimers.class})
@Import(WorkerScheduleLeadershipConfiguration.class)
class WorkerBenchmarkReportConfiguration {
    @Bean
    @ConditionalOnMissingBean(BenchmarkReportPublication.class)
    BenchmarkReportPublication legacyBenchmarkReportPublication(JdbcTemplate jdbc, ObjectMapper json,
            BenchmarkRunQueries runs, PlatformTransactionManager transactions, BenchmarkJudgeDefaults defaults) {
        return new BenchmarkReportPublication(jdbc, json, runs, transactions, defaults);
    }

    @Bean
    WorkerBenchmarkReportTimer workerBenchmarkReportTimer(BenchmarkReportPublication reports,
            WorkerScheduleLeadership leadership) {
        return new WorkerBenchmarkReportTimer(reports, leadership);
    }
}

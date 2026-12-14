package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Import({ApiBenchmarkAuthoringConfiguration.class, ApiBenchmarkCommandConfiguration.class,
        ApiBenchmarkReadConfiguration.class, ApiBenchmarkReportReadConfiguration.class,
        WorkerBenchmarkReadConfiguration.class, WorkerBenchmarkRuntimeConfiguration.class,
        WorkerBenchmarkAssistantConfiguration.class})
class StandaloneBenchmarkConfiguration {
    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
    BenchmarkReportQueries benchmarkReportQueries(JdbcTemplate jdbc, ObjectMapper json, BenchmarkRunQueries runs,
            BenchmarkJudgeDefaults defaults) {
        return new BenchmarkReportQueries(jdbc, json, runs, defaults);
    }
}

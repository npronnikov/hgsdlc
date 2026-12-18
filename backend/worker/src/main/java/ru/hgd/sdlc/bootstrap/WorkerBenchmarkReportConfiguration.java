package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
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
    WorkerBenchmarkReportTimer workerBenchmarkReportTimer(BenchmarkReportPublication reports,
            WorkerScheduleLeadership leadership) {
        return new WorkerBenchmarkReportTimer(reports, leadership);
    }
}

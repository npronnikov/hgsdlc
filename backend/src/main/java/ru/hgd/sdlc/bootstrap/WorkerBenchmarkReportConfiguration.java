package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"hgsdlc.worker.enabled", WorkerSchemaRuntimeConfiguration.SCHEMA_ENABLED}, havingValue = "true")
@Conditional(WorkerRuntimeConfiguration.RuntimeRole.class)
class WorkerBenchmarkReportConfiguration {
    @Bean
    WorkerScheduleLeadership workerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            SystemSettingStore settings, PlatformTransactionManager transactions) {
        return new WorkerScheduleLeadership(session, registry, settings, transactions);
    }

    @Bean
    WorkerBenchmarkReportTimer workerBenchmarkReportTimer(BenchmarkReportService reports, WorkerScheduleLeadership leadership) {
        return new WorkerBenchmarkReportTimer(reports, leadership);
    }

    record WorkerBenchmarkReportTimer(BenchmarkReportService reports, WorkerScheduleLeadership leadership) {
        @Scheduled(fixedDelayString = "${benchmark.comparison-interval-ms:10000}",
                initialDelayString = "${benchmark.comparison-initial-delay-ms:25000}")
        public void publish() {
            if (leadership.elect()) {
                reports.compareCompletedAsLeader(leadership);
            }
        }
    }
}

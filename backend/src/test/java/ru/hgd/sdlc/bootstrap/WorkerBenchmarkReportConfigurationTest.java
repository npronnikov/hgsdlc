package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.WorkerBenchmarkReportConfiguration.WorkerBenchmarkReportTimer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WorkerBenchmarkReportConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(WorkerBenchmarkReportConfiguration.class)
            .withPropertyValues("hgsdlc.worker.enabled=true", "hgsdlc.worker.schema-v2.enabled=true");

    @ParameterizedTest
    @ValueSource(strings = {"worker", "standalone"})
    void v2RuntimeWiresTheReportTimer(String role) {
        contextRunner.withPropertyValues("hgsdlc.application.role=" + role)
                .withBean(WorkerRegistrationSession.class, () -> mock(WorkerRegistrationSession.class))
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .withBean(SystemSettingStore.class, () -> mock(SystemSettingStore.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(BenchmarkReportService.class, () -> mock(BenchmarkReportService.class))
                .run(context -> assertThat(context)
                        .hasSingleBean(WorkerScheduleLeadership.class)
                        .hasSingleBean(WorkerBenchmarkReportTimer.class));
    }

    @Test
    void apiDoesNotWireElectionOrTheReportTimer() {
        contextRunner.withPropertyValues("hgsdlc.application.role=api")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(WorkerScheduleLeadership.class)
                        .doesNotHaveBean(WorkerBenchmarkReportTimer.class));
    }

    @Test
    void legacyStandaloneUsesItsExistingReportTimer() {
        contextRunner.withPropertyValues("hgsdlc.worker.schema-v2.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(WorkerScheduleLeadership.class)
                        .doesNotHaveBean(WorkerBenchmarkReportTimer.class));
    }
}

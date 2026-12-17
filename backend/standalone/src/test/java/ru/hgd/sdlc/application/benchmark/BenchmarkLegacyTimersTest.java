package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

class BenchmarkLegacyTimersTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "legacy")
    void legacyTimersOnlyTouchTheDatabaseInTheLegacyFixture(String fixture) {
        try (var context = new AnnotationConfigApplicationContext()) {
            if (fixture != null) {
                TestPropertyValues.of("hgsdlc.test.worker-fixture=" + fixture).applyTo(context);
            }
            var jdbc = mock(JdbcTemplate.class);
            context.registerBean(PlatformTransactionManager.class,
                    () -> mock(PlatformTransactionManager.class));
            context.registerBean(CatalogExecutionSnapshots.class,
                    () -> mock(CatalogExecutionSnapshots.class));
            context.registerBean(RuntimeStartupAdmission.class, () -> {
                var startup = new RuntimeStartupAdmission();
                startup.applicationReady();
                return startup;
            });
            context.registerBean(BenchmarkDispatcher.class, () -> new BenchmarkDispatcher(jdbc,
                    null, null, null, null, null, null, null, null, null, null));
            context.registerBean(BenchmarkEvidenceService.class, () -> new BenchmarkEvidenceService(jdbc,
                    null, null, null, null, null, null));
            context.registerBean(BenchmarkJudgeService.class, () -> new BenchmarkJudgeService(jdbc,
                    null, null, mock(AcpProcessLifecyclePort.class), null, null, null, null, null));
            context.registerBean(BenchmarkReportService.class, () -> new BenchmarkReportService(jdbc,
                    null, null, null, null));
            context.refresh();

            boolean legacy = "legacy".equals(fixture);
            assertAll(
                    () -> assertDatabaseAccess(jdbc, "candidate dispatch", legacy,
                            context.getBean(BenchmarkDispatcher.class)::tick),
                    () -> assertDatabaseAccess(jdbc, "evidence", legacy,
                            context.getBean(BenchmarkEvidenceService.class)::collectPending),
                    () -> assertDatabaseAccess(jdbc, "judge", legacy,
                            context.getBean(BenchmarkJudgeService.class)::judgePending),
                    () -> assertDatabaseAccess(jdbc, "report publication", legacy,
                            context.getBean(BenchmarkReportService.class)::compareCompleted));
        }
    }

    private static void assertDatabaseAccess(JdbcTemplate jdbc, String timer, boolean expected, Runnable tick) {
        clearInvocations(jdbc);
        tick.run();
        assertThat(mockingDetails(jdbc).getInvocations().isEmpty()).as(timer + " skipped database access")
                .isEqualTo(!expected);
    }
}

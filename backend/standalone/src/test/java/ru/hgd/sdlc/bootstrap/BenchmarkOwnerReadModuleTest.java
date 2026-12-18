package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkSourceController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalSourceReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceInspector;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceWorkspace;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDefinitionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;

import java.net.URL;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BenchmarkOwnerReadModuleTest {
    @Test
    void apiOwnsPublicJudgeLogRouteAndRouting() {
        assertThat(location(BenchmarkJudgeLogController.class)).isEqualTo(location(RunWorkspaceReadController.class));
        assertThat(location(BenchmarkJudgeLogService.class)).isEqualTo(location(RunWorkspaceReadController.class));
    }

    @Test
    void workerOwnsBothInternalBenchmarkReadRoutes() {
        assertThat(location(WorkerBenchmarkSourceController.class)).isEqualTo(location(WorkerRunAccess.class));
        assertThat(location(WorkerBenchmarkJudgeLogController.class)).isEqualTo(location(WorkerRunAccess.class));
    }

    @Test
    void workerOwnsLocalBenchmarkFiles() {
        assertThat(location(BenchmarkJudgeLogFiles.class)).isEqualTo(location(WorkerRunAccess.class));
        assertThat(location(BenchmarkSourceInspector.class)).isEqualTo(location(WorkerRunAccess.class));
        assertThat(location(BenchmarkSourceWorkspace.class)).isEqualTo(location(WorkerRunAccess.class));
    }

    @Test
    void evaluationWorkflowOwnsDurableBenchmarkReads() {
        assertThat(location(BenchmarkJudgeLogLookup.class)).isEqualTo(location(BenchmarkBasketService.class));
        assertThat(location(BenchmarkCaseOwnership.class)).isEqualTo(location(BenchmarkBasketService.class));
        assertThat(location(BenchmarkDefinitionService.class)).isEqualTo(location(BenchmarkBasketService.class));
        assertThat(location(BenchmarkRunService.class)).isEqualTo(location(BenchmarkBasketService.class));
    }

    @Test
    void ownedApiDoesNotRegisterWorkerFilesystemReaders() {
        new ApplicationContextRunner().withUserConfiguration(ApiBenchmarkReadConfiguration.class,
                        WorkerBenchmarkReadConfiguration.class)
                .withPropertyValues("hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=v2")
                .withBean(BenchmarkJudgeLogLookup.class, () -> mock(BenchmarkJudgeLogLookup.class))
                .run(context -> assertThat(context).hasSingleBean(BenchmarkJudgeLogController.class)
                        .doesNotHaveBean(BenchmarkLocalJudgeLogReader.class)
                        .doesNotHaveBean(BenchmarkLocalSourceReader.class)
                        .doesNotHaveBean(WorkerBenchmarkSourceController.class)
                        .doesNotHaveBean(WorkerBenchmarkJudgeLogController.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"legacy", "foundation"})
    void previousSchemaApiStillUsesLocalReadersInTheCombinedApplication(String schema) {
        new ApplicationContextRunner().withUserConfiguration(ApiBenchmarkReadConfiguration.class,
                        WorkerBenchmarkReadConfiguration.class)
                .withPropertyValues("hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=" + schema)
                .withBean(BenchmarkJudgeLogLookup.class, () -> mock(BenchmarkJudgeLogLookup.class))
                .withBean(BenchmarkSourceAccess.class, () -> mock(BenchmarkSourceAccess.class))
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .withBean(BenchmarkSourceRuns.class, () -> mock(BenchmarkSourceRuns.class))
                .withBean(RunWorkspacePaths.class, () -> mock(RunWorkspacePaths.class))
                .run(context -> assertThat(context).hasSingleBean(BenchmarkJudgeLogController.class)
                        .hasSingleBean(BenchmarkLocalJudgeLogReader.class)
                        .hasSingleBean(BenchmarkLocalSourceReader.class)
                        .doesNotHaveBean(WorkerBenchmarkSourceController.class)
                        .doesNotHaveBean(WorkerBenchmarkJudgeLogController.class));
    }

    private static URL location(Class<?> component) {
        return component.getProtectionDomain().getCodeSource().getLocation();
    }
}

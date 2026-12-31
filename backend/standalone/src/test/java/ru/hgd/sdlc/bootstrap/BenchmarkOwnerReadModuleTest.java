package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkSourceController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalSourceReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceInspector;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceWorkspace;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDefinitionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkOwnerReadModuleTest {
    @TempDir
    Path workspace;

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
                        WorkerBenchmarkReadConfiguration.class, WorkerOwnerReadConfiguration.class,
                        WorkerBenchmarkSourceController.class, WorkerBenchmarkJudgeLogController.class)
                .withPropertyValues("hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=true")
                .withBean(BenchmarkJudgeLogLookup.class, () -> mock(BenchmarkJudgeLogLookup.class))
                .withBean(WorkerRegistryRepository.class, () -> mock(WorkerRegistryRepository.class))
                .withBean(WorkerSessionQuery.class, () -> mock(WorkerSessionQuery.class))
                .withBean(AuthorizationViews.class, () -> mock(AuthorizationViews.class))
                .withBean(RunWorkerQueueRepository.class, () -> mock(RunWorkerQueueRepository.class))
                .withBean(WorkerSettingQueries.class, () -> mock(WorkerSettingQueries.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> assertThat(context).hasSingleBean(BenchmarkJudgeLogController.class)
                        .hasSingleBean(WorkerHttpClient.class)
                        .hasSingleBean(BenchmarkJudgeLogReader.class)
                        .hasSingleBean(BenchmarkSourceReader.class)
                        .doesNotHaveBean(BenchmarkLocalJudgeLogReader.class)
                        .doesNotHaveBean(BenchmarkLocalSourceReader.class)
                        .doesNotHaveBean(WorkerBenchmarkSourceController.class)
                        .doesNotHaveBean(WorkerBenchmarkJudgeLogController.class));
    }

    @Test
    void standaloneUsesLocalOwnerReaders() throws Exception {
        var owner = new Identity("worker_solo", UUID.randomUUID());
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(owner);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var registry = mock(WorkerRegistryRepository.class);
        Path root = workspace.toRealPath();
        var registration = new Registration(owner, URI.create("http://localhost:8080"), root.toString(), "local", 1);
        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(
                new Entry(registration, State.READY, Instant.now(), 0, false, null)));
        UUID runId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID evaluationId = UUID.randomUUID();
        Path caseRoot = root.resolve("benchmark-evidence").resolve(runId.toString()).resolve("case-1");
        Files.writeString(Files.createDirectories(caseRoot.resolve("judge")).resolve("attempt-1.stderr.log"),
                "local owner log");
        var lookup = mock(BenchmarkJudgeLogLookup.class);
        when(lookup.locate(runId, caseId, evaluationId, "stderr", 0)).thenReturn(
                new BenchmarkJudgeLogLookup.Location(caseRoot.toString(), 1, "VALID", owner.workerId(), 1, UUID.randomUUID()));

        new ApplicationContextRunner().withUserConfiguration(ApiBenchmarkReadConfiguration.class,
                        WorkerBenchmarkReadConfiguration.class, WorkerOwnerReadConfiguration.class,
                        WorkerBenchmarkSourceController.class, WorkerBenchmarkJudgeLogController.class)
                .withPropertyValues("hgsdlc.application.role=standalone", "hgsdlc.scheduler.enabled=true")
                .withBean(BenchmarkJudgeLogLookup.class, () -> lookup)
                .withBean(BenchmarkSourceAccess.class, () -> mock(BenchmarkSourceAccess.class))
                .withBean(WorkerRegistryRepository.class, () -> registry)
                .withBean(WorkerRegistrationSession.class, () -> session)
                .withBean(BenchmarkSourceRuns.class, () -> mock(BenchmarkSourceRuns.class))
                .withBean(RunWorkspacePaths.class, () -> mock(RunWorkspacePaths.class))
                .withBean(BenchmarkCaseOwnership.class, () -> mock(BenchmarkCaseOwnership.class))
                .withBean(ProcessExecutionPort.class, () -> mock(ProcessExecutionPort.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(BenchmarkJudgeLogController.class)
                            .hasSingleBean(BenchmarkLocalJudgeLogReader.class)
                            .hasSingleBean(BenchmarkLocalSourceReader.class)
                            .hasSingleBean(BenchmarkSourceWorkspace.class)
                            .doesNotHaveBean(BenchmarkJudgeLogReader.class)
                            .doesNotHaveBean(BenchmarkSourceReader.class)
                            .doesNotHaveBean(WorkerBenchmarkSourceController.class)
                            .doesNotHaveBean(WorkerBenchmarkJudgeLogController.class);
                    assertThat(context.getBean(BenchmarkJudgeLogService.class)
                            .read(runId, caseId, evaluationId, "stderr", 0).content()).isEqualTo("local owner log");
                });
    }

    private static URL location(Class<?> component) {
        return component.getProtectionDomain().getCodeSource().getLocation();
    }
}

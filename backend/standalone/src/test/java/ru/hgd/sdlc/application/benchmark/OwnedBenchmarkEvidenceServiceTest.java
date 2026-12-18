package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;
import ru.hgd.sdlc.application.execution.service.WorkerOwnerAdmissionService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class OwnedBenchmarkEvidenceServiceTest {
    @TempDir Path temp;
    final UUID parentId = UUID.randomUUID();
    final UUID caseId = UUID.randomUUID();
    final UUID sourceId = UUID.randomUUID();
    final UUID candidateId = UUID.randomUUID();
    final UUID projectId = UUID.randomUUID();
    final WorkerRegistryRepository.Identity owner = new WorkerRegistryRepository.Identity("local-owner", UUID.randomUUID());
    final ObjectMapper json = new ObjectMapper();
    final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    final RunRepositoryRepository repositories = mock(RunRepositoryRepository.class);
    final BenchmarkLocalSourceReader sourceReader = mock(BenchmarkLocalSourceReader.class);
    final RunActivityRegistry activities = new RunActivityRegistry();
    final List<UUID> gitContexts = new ArrayList<>();
    final List<Path> gitStdoutPaths = new ArrayList<>();
    JdbcTemplate jdbc;
    OwnedBenchmarkEvidenceService evidence;
    WorkerRegistrationSession registration;
    Path sourceRoot;
    Path candidateRoot;
    Path evidenceRoot;
    Runnable afterGit = () -> {};

    public static OffsetDateTime databaseTime() {
        return OffsetDateTime.now();
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() throws Exception {
        Path workspace = temp.toRealPath();
        jdbc = spy(new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + caseId + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1")));
        jdbc.execute("CREATE ALIAS clock_timestamp FOR 'ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceServiceTest.databaseTime'");
        jdbc.execute("""
                CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, status TEXT, project_id UUID, config_json TEXT,
                    started_at TIMESTAMP WITH TIME ZONE, finished_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, ordinal INT,
                    worker_id TEXT, source_run_id UUID, source_run_uuid UUID, candidate_run_id UUID, candidate_run_uuid UUID,
                    source_manifest_json TEXT, status TEXT, dispatch_lease_until TIMESTAMP WITH TIME ZONE, dispatch_token UUID,
                    judge_status TEXT, error_code TEXT, error_message TEXT, availability_status TEXT, health_reason TEXT,
                    health_checked_at TIMESTAMP WITH TIME ZONE, finished_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE runs(id UUID PRIMARY KEY, worker_id TEXT, project_id UUID, launch_source TEXT,
                    workspace_root TEXT, status TEXT, cleared_at TIMESTAMP WITH TIME ZONE, resource_version BIGINT)
                """);
        jdbc.execute("CREATE TABLE run_workers(worker_id TEXT PRIMARY KEY, incarnation_id UUID, state TEXT)");
        jdbc.execute("""
                CREATE TABLE benchmark_case_evidence(id UUID PRIMARY KEY, run_case_id UUID UNIQUE,
                    root_path TEXT, manifest_json TEXT, manifest_sha256 TEXT, created_at TIMESTAMP WITH TIME ZONE)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_process_metrics(id UUID PRIMARY KEY, run_case_id UUID UNIQUE, metrics_json TEXT,
                    computed_at TIMESTAMP WITH TIME ZONE)
                """);
        jdbc.execute("CREATE TABLE node_executions(run_id UUID)");
        jdbc.execute("CREATE TABLE gate_instances(run_id UUID)");
        jdbc.execute("CREATE TABLE audit_events(run_id UUID, event_type TEXT)");
        sourceRoot = workspace.resolve("runs").resolve(sourceId.toString());
        candidateRoot = workspace.resolve("runs").resolve(candidateId.toString());
        evidenceRoot = workspace.resolve("benchmark-evidence").resolve(parentId.toString()).resolve("case-1");
        Files.createDirectories(sourceRoot.resolve(".hgsdlc"));
        Files.createDirectories(candidateRoot.resolve(".hgsdlc"));
        Files.writeString(sourceRoot.resolve(".hgsdlc/reference.txt"), "reference trace");
        Files.writeString(candidateRoot.resolve(".hgsdlc/candidate.txt"), "candidate trace");

        Map<String, Map<String, String>> frozen = new java.util.LinkedHashMap<>();
        for (String alias : List.of("app", "tests")) {
            Path sourceRepo = Files.createDirectory(sourceRoot.resolve(alias));
            git(sourceRepo, "init");
            Files.writeString(sourceRepo.resolve("tracked.txt"), "initial\n");
            git(sourceRepo, "add", ".");
            git(sourceRepo, "-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-m", "initial");
            git(candidateRoot, "clone", "--no-hardlinks", sourceRepo.toString(), alias);
            String base = git(sourceRepo, "rev-parse", "HEAD");
            frozen.put(alias, Map.of("base_sha", base, "head_sha", base, "repository_path", sourceRepo.toString()));
            Files.writeString(sourceRepo.resolve("tracked.txt"), "reference edit\n");
            Files.writeString(candidateRoot.resolve(alias).resolve("new.txt"), "candidate untracked\n");
        }
        String config = "{\"repository_aliases\":[\"app\",\"tests\"]}";
        String frozenJson = json.writeValueAsString(Map.of("repositories", frozen));
        jdbc.update("INSERT INTO benchmark_runs VALUES(?, 'RUNNING', ?, ?, clock_timestamp(), NULL, 0)",
                parentId, projectId, config);
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,worker_id,source_run_id,source_run_uuid,
                    candidate_run_id,candidate_run_uuid,source_manifest_json,status,resource_version)
                VALUES(?,?,1,?,?,?,?,?,?,'EVIDENCE_PENDING',0)
                """, caseId, parentId, owner.workerId(), sourceId, sourceId, candidateId, candidateId, frozenJson);
        jdbc.update("INSERT INTO run_workers VALUES(?,?,'READY')", owner.workerId(), owner.incarnationId());
        var source = RunEntity.builder().id(sourceId).projectId(projectId).status(RunStatus.COMPLETED)
                .workspaceRoot(sourceRoot.toString()).launchSource(RunLaunchSource.PRODUCT_UI).build();
        var candidate = RunEntity.builder().id(candidateId).projectId(projectId).status(RunStatus.COMPLETED)
                .workspaceRoot(candidateRoot.toString()).launchSource(RunLaunchSource.BENCHMARK).benchmarkProtected(true).build();
        for (RunEntity run : List.of(source, candidate)) {
            jdbc.update("INSERT INTO runs VALUES(?,?,?,?,?,'COMPLETED',NULL,0)", run.getId(), owner.workerId(),
                    projectId, run.getLaunchSource().name(), run.getWorkspaceRoot());
            when(runs.findById(run.getId())).thenReturn(Optional.of(run));
            when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(
                    RunRepositoryEntity.builder().alias("app").baseHeadSha(frozen.get("app").get("base_sha")).build(),
                    RunRepositoryEntity.builder().alias("tests").baseHeadSha(frozen.get("tests").get("base_sha")).build()));
        }

        registration = mock(WorkerRegistrationSession.class);
        when(registration.identity()).thenReturn(owner);
        when(registration.acceptsWork()).thenReturn(true);
        var local = (ObjectProvider<WorkerRegistrationSession>) mock(ObjectProvider.class);
        when(local.getIfAvailable()).thenReturn(registration);
        var activityProvider = (ObjectProvider<RunActivityRegistry>) mock(ObjectProvider.class);
        when(activityProvider.getObject()).thenReturn(activities);
        var registered = new WorkerRegistryRepository.Registration(owner, URI.create("http://worker.test"),
                workspace.toString(), "test", 2);
        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(new WorkerRegistryRepository.Entry(
                registered, WorkerRegistryRepository.State.READY, Instant.now(), 0, false, null)));
        when(registry.lockReadyIncarnations(any())).thenAnswer(call -> jdbc.queryForObject("""
                SELECT COUNT(*) FROM run_workers WHERE worker_id=? AND incarnation_id=? AND state='READY'
                """, Integer.class, owner.workerId(), owner.incarnationId()) == 1);

        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwner(sourceId)).thenReturn(Optional.of(owner.workerId()));
        when(queue.findOwner(candidateId)).thenReturn(Optional.of(owner.workerId()));
        when(sourceReader.inspect(BenchmarkSourceFixtures.snapshot(source), List.of("app", "tests"), owner)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of("repositories", frozen));
        });
        var processAdapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runs));
        ProcessExecutionPort processes = request -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            gitContexts.add(request.runId());
            gitStdoutPaths.add(request.stdoutPath());
            var result = processAdapter.execute(request);
            afterGit.run();
            return result;
        };
        var settings = mock(SettingsService.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 2));
        var paths = new RunWorkspacePaths(settings, null);
        var workspaceAccess = new BenchmarkSourceWorkspace(new BenchmarkCaseOwnershipAdapter(new BenchmarkSourceOwnerAccess(registry, queue)), local, paths, processes);
        var tx = new DataSourceTransactionManager(jdbc.getDataSource());
        var evidenceRepository = new OwnedBenchmarkEvidenceRepository(jdbc, tx, new WorkerOwnerAdmissionService(registry));
        var collector = new WorkerBenchmarkEvidenceCollector(evidenceRepository, activityProvider, registry, workspaceAccess,
                new BenchmarkSourceRunsService(runs, repositories), sourceReader, processes, json);
        evidence = new OwnedBenchmarkEvidenceService(evidenceRepository, local, activityProvider,
                new BenchmarkWorkDispatcher(Runnable::run, settings), collector);
    }

    @Test
    void publishesBothAliasesAndSeparateInputsOnTheOwner() throws Exception {
        evidence.collectPending();
        evidence.collectPending();

        assertEquals("JUDGING", status());
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertEquals(evidenceRoot.toString(), jdbc.queryForObject("SELECT root_path FROM benchmark_case_evidence", String.class));
        Path judge = evidenceRoot.resolve("judge");
        String manifest = Files.readString(judge.resolve("evidence-manifest.json"));
        assertEquals(manifest, jdbc.queryForObject("SELECT manifest_json FROM benchmark_case_evidence", String.class));
        assertEquals(Files.readString(judge.resolve("process-metrics.json")),
                jdbc.queryForObject("SELECT metrics_json FROM benchmark_process_metrics", String.class));
        assertEquals("RUN_WORKSPACES", json.readTree(manifest).path("storage_mode").asText());
        assertEquals(sourceRoot.toString(), json.readTree(manifest).path("source_workspace").asText());
        assertEquals(candidateRoot.toString(), json.readTree(manifest).path("candidate_workspace").asText());
        assertNotEquals(json.readTree(manifest).path("source_runtime_sha256"), json.readTree(manifest).path("candidate_runtime_sha256"));
        for (String alias : List.of("app", "tests")) {
            assertTrue(Files.readString(judge.resolve("patches/" + alias + "-base.patch")).contains("+reference edit"));
            assertTrue(Files.readString(judge.resolve("patches/" + alias + "-challenger.patch")).contains("+candidate untracked"));
        }
        assertFalse(gitContexts.isEmpty());
        assertTrue(gitContexts.stream().allMatch(caseId::equals));
        verify(sourceReader).inspect(argThat(run -> sourceId.equals(run.id())), eq(List.of("app", "tests")), eq(owner));
    }

    @Test
    void archiveCancellationUsesTheH2DatabaseClockAndClosesTheParent() {
        var projects = mock(ProjectRepository.class);
        when(projects.lockById(projectId)).thenReturn(Optional.of(Project.builder().id(projectId)
                .status(ProjectStatus.ARCHIVED).build()));
        jdbc.update("""
                UPDATE benchmark_run_cases SET status='PENDING', candidate_run_id=NULL, candidate_run_uuid=NULL,
                    dispatch_token=?, dispatch_lease_until=clock_timestamp()
                WHERE id=?
                """, UUID.randomUUID(), caseId);
        var dispatch = new OwnedBenchmarkDispatchRepository(jdbc, projects, new WorkerOwnerAdmissionService(registry), null);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));

        transaction.executeWithoutResult(ignored -> dispatch.cancelUnstartedCasesForArchivedProject(parentId, projectId, owner));

        assertEquals("CANCELLED", status());
        var item = jdbc.queryForMap("""
                SELECT error_code,dispatch_token,dispatch_lease_until,finished_at FROM benchmark_run_cases WHERE id=?
                """, caseId);
        assertEquals("PROJECT_ARCHIVED", item.get("error_code"));
        assertNull(item.get("dispatch_token"));
        assertNull(item.get("dispatch_lease_until"));
        assertNotNull(item.get("finished_at"));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, parentId));
    }

    @Test
    void foreignCaseIsSkippedBeforeRunLookupOrGit() {
        jdbc.update("UPDATE benchmark_run_cases SET worker_id='other-owner'");

        evidence.collectPending();

        assertEquals("EVIDENCE_PENDING", status());
        assertFalse(Files.exists(evidenceRoot.getParent()));
        verifyNoInteractions(runs);
        assertTrue(gitContexts.isEmpty());
    }

    @Test
    void losingIncarnationDuringGitFencesPublicationAndFailure() {
        afterGit = () -> jdbc.update("UPDATE run_workers SET incarnation_id=?", UUID.randomUUID());

        evidence.collectPending();

        assertEquals("EVIDENCE_COLLECTING", status());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_case_evidence", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_process_metrics", Integer.class));
        assertFalse(Files.exists(evidenceRoot.resolve("judge")));
    }

    @Test
    void retriesAnIncompleteStageAndKeepsNewStagingInsideTheCaseDirectory() throws Exception {
        Path partial = Files.createDirectories(evidenceRoot.resolve(".evidence-interrupted/judge/patches"))
                .resolve("partial.patch");
        Files.writeString(partial, "incomplete");
        afterGit = () -> assertFalse(Files.exists(evidenceRoot.resolve("judge")));

        evidence.collectPending();

        assertEquals("JUDGING", status());
        assertTrue(Files.isRegularFile(evidenceRoot.resolve("judge/evidence-manifest.json")));
        assertFalse(gitStdoutPaths.isEmpty());
        assertTrue(gitStdoutPaths.stream().allMatch(path -> path.startsWith(evidenceRoot)));
        try (var siblings = Files.list(evidenceRoot.getParent())) {
            assertEquals(List.of(evidenceRoot), siblings.toList());
        }
    }

    @Test
    void recoveryValidatesPublishedFilesAndRetriesTheAtomicHandoff() throws Exception {
        doThrow(new ProcessDeath()).doCallRealMethod().when(jdbc)
                .update(startsWith("INSERT INTO benchmark_process_metrics"), any(Object[].class));

        assertThrows(ProcessDeath.class, evidence::collectPending);

        assertEquals("EVIDENCE_COLLECTING", status());
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
        var manifest = evidenceRoot.resolve("judge/evidence-manifest.json");
        String originalManifest = Files.readString(manifest);
        expireClaim();

        evidence.collectPending();
        evidence.collectPending();

        assertEquals("JUDGING", status());
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
        assertEquals(originalManifest, Files.readString(manifest));
    }

    @Test
    void recoveryRejectsUncommittedChangesAfterTheFilesWereFrozen() throws Exception {
        doThrow(new ProcessDeath()).when(jdbc)
                .update(startsWith("INSERT INTO benchmark_process_metrics"), any(Object[].class));
        assertThrows(ProcessDeath.class, evidence::collectPending);
        Files.writeString(candidateRoot.resolve("app/new.txt"), "substituted untracked content");
        expireClaim();

        evidence.collectPending();

        assertEquals("EVIDENCE_FAILED", status());
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
    }

    @Test
    void leaseExpiryAtPublicationRollsBackBothDatabaseRecords() {
        doAnswer(call -> {
            int inserted = (Integer) call.callRealMethod();
            expireClaim();
            return inserted;
        }).when(jdbc).update(startsWith("INSERT INTO benchmark_process_metrics"), any(Object[].class));

        evidence.collectPending();

        assertEquals("EVIDENCE_COLLECTING", status());
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
        assertTrue(Files.isRegularFile(evidenceRoot.resolve("judge/evidence-manifest.json")));
    }

    @Test
    void redirectedEvidenceDirectoryCannotBeUsed() throws Exception {
        Path outside = Files.createTempDirectory(temp, "elsewhere");
        Files.createSymbolicLink(evidenceRoot.getParent().getParent(), outside);

        evidence.collectPending();

        assertEquals("EVIDENCE_FAILED", status());
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        try (var files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
        assertTrue(gitContexts.isEmpty());
    }

    private static final class ProcessDeath extends Error {}

    private void expireClaim() {
        jdbc.update("UPDATE benchmark_run_cases SET dispatch_lease_until=clock_timestamp() - interval '1' minute");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class);
    }

    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.strip();
    }
}

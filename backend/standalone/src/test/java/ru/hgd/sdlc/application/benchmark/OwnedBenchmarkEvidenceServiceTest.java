package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.support.BenchmarkJudgeAcpTurn;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    WorkerRegistryRepository registry;
    RunWorkerQueueRepository queue;
    BenchmarkCaseOwnership ownership;
    BenchmarkSourceRunsService sourceRuns;
    BenchmarkJudgeOperations judgeOperations;
    DataSourceTransactionManager transactions;
    AcpProcessSettings settings;
    final AcpRuntimePort acp = mock(AcpRuntimePort.class);
    final CatalogExecutionSnapshots catalogSnapshots = mock(CatalogExecutionSnapshots.class);
    final AcpProcessLifecyclePort processes = mock(AcpProcessLifecyclePort.class);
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

    @BeforeEach
    void setup() throws Exception {
        Path workspace = temp.toRealPath();
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + caseId + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        WorkerSchemaTestDatabase.migrate(dataSource);
        jdbc = spy(new JdbcTemplate(dataSource));
        transactions = new DataSourceTransactionManager(dataSource);
        var team = UUID.randomUUID();
        var provider = UUID.randomUUID();
        var basket = UUID.randomUUID();
        var definition = UUID.randomUUID();
        var judgeConfig = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',clock_timestamp(),clock_timestamp())",
                team, "Evidence team " + team);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?,?,'GITHUB',clock_timestamp(),clock_timestamp())
                """, provider, "Evidence SCM " + provider);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,clock_timestamp(),clock_timestamp())
                """, projectId, "Evidence project " + projectId, team, provider);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,state,last_heartbeat_at,capacity,endpoint_uri,
                    workspace_root,execution_profile_key,settings_applied_revision)
                VALUES (?,?,'READY',clock_timestamp(),4,'http://worker.test',?,'test',0)
                """, owner.workerId(), owner.incarnationId(), workspace.toString());
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at)
                VALUES (?,?,'reference@1','["app","tests"]','operator',clock_timestamp(),clock_timestamp())
                """, basket, projectId);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','operator',clock_timestamp(),clock_timestamp())
                """, definition, projectId, basket);
        String config = "{\"repository_aliases\":[\"app\",\"tests\"]}";
        String challengerYaml = "id: challenger\n";
        var challenger = FlowVersion.builder().id(UUID.randomUUID()).canonicalName("challenger@1").codingAgent("qwen")
                .status(FlowStatus.DRAFT).flowYaml(challengerYaml).checksum(ChecksumUtil.sha256(challengerYaml)).build();
        String catalogSnapshot = json.writeValueAsString(new CatalogExecutionSnapshots.Snapshot(challenger, Map.of(), Map.of()));
        jdbc.update("""
                INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at,started_at,catalog_snapshot_json)
                VALUES (?,?,?,?,'reference@1','challenger@1','OTHER_FLOW','MANUAL','RUNNING',?, 'operator',clock_timestamp(),clock_timestamp(),?)
                """, parentId, definition, projectId, basket, config, catalogSnapshot);
        String schema = BenchmarkJudgeDefaults.CORE_SCHEMA;
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id,benchmark_run_id,name,model,instruction,skills_json,subagents_json,
                    schema_json,schema_hash,created_at)
                VALUES (?,?,'Judge','model','Compare ../base and ../challenger.','[]','[]',?,?,clock_timestamp())
                """, judgeConfig, parentId, schema, ChecksumUtil.sha256(schema));
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judgeConfig, parentId);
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
        String frozenJson = json.writeValueAsString(Map.of("repositories", frozen));
        var source = RunEntity.builder().id(sourceId).projectId(projectId).status(RunStatus.COMPLETED)
                .workspaceRoot(sourceRoot.toString()).launchSource(RunLaunchSource.PRODUCT_UI).flowSnapshotJson("{}")
                .targetBranch("main").benchmarkProtected(true).build();
        var candidate = RunEntity.builder().id(candidateId).projectId(projectId).status(RunStatus.COMPLETED)
                .workspaceRoot(candidateRoot.toString()).launchSource(RunLaunchSource.BENCHMARK).benchmarkProtected(true)
                .flowSnapshotJson("{}").targetBranch("main").build();
        for (RunEntity run : List.of(source, candidate)) {
            jdbc.update("""
                    INSERT INTO runs(id,worker_id,project_id,target_branch,work_branch,gate_mode,flow_canonical_name,flow_snapshot_json,
                        launch_source,workspace_root,status,current_node_id,feature_request,created_by,created_at,finished_at,
                        benchmark_protected,checkpoint_mode)
                    VALUES (?,?,?,'main','benchmark-work','REQUIRE_ALL_GATES','test@1','{}',?,?,'COMPLETED','done','Compare feature','operator',
                        clock_timestamp(),clock_timestamp(),true,'PER_ATTEMPT')
                    """, run.getId(), owner.workerId(), projectId, run.getLaunchSource().name(), run.getWorkspaceRoot());
            when(runs.findById(run.getId())).thenReturn(Optional.of(run));
            when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(
                    RunRepositoryEntity.builder().alias("app").baseHeadSha(frozen.get("app").get("base_sha")).build(),
                    RunRepositoryEntity.builder().alias("tests").baseHeadSha(frozen.get("tests").get("base_sha")).build()));
        }

        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,worker_id,source_run_id,source_run_uuid,
                    candidate_run_id,candidate_run_uuid,source_manifest_json,feature_request,status,judge_status,availability_status)
                VALUES(?,?,1,?,?,?,?,?,?,'Compare feature','EVIDENCE_PENDING','NOT_RUN','HEALTHY')
                """, caseId, parentId, owner.workerId(), sourceId, sourceId, candidateId, candidateId, frozenJson);
        registration = mock(WorkerRegistrationSession.class);
        when(registration.identity()).thenReturn(owner);
        when(registration.acceptsWork()).thenReturn(true);
        var named = new NamedParameterJdbcTemplate(jdbc);
        var workerSettings = mock(WorkerSettingQueries.class);
        registry = new WorkerRegistryRepositoryImpl(named, workerSettings);
        queue = new RunWorkerQueueRepositoryImpl(named, registry, workerSettings);
        ownership = new BenchmarkCaseOwnershipAdapter(new BenchmarkSourceOwnerAccess(registry, queue));
        sourceRuns = new BenchmarkSourceRunsService(runs, repositories);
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
        settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 2));
        var paths = new RunWorkspacePaths(mock(WorkspaceRootProvider.class), null);
        var workspaceAccess = new BenchmarkSourceWorkspace(ownership, registration, paths, processes);
        var evidenceRepository = new OwnedBenchmarkEvidenceRepository(jdbc, transactions, new WorkerOwnerAdmissionService(registry));
        var collector = new WorkerBenchmarkEvidenceCollector(evidenceRepository, activities, registry, workspaceAccess,
                sourceRuns, sourceReader, processes, json);
        evidence = new OwnedBenchmarkEvidenceService(evidenceRepository, registration, activities,
                new BenchmarkWorkDispatcher(Runnable::run, settings), collector);
        var judge = new BenchmarkJudgeExecution(json, new BenchmarkJudgeAcpTurn(acp), mock(BenchmarkJudgeResources.class),
                catalogSnapshots);
        judgeOperations = new WorkerBenchmarkJudgeOperations(registry, judge, processes, sourceRuns, queue, paths, json);
        when(this.processes.reserveBenchmarkSlot(any())).thenReturn(true);
        when(acp.executeNodeTurn(any())).thenReturn(validResult());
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
        jdbc.update("UPDATE projects SET status='ARCHIVED' WHERE id=?", projectId);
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
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,state,last_heartbeat_at,capacity,endpoint_uri,
                    workspace_root,execution_profile_key) VALUES ('other-owner',?,'READY',clock_timestamp(),1,'http://other.test','/other','test')
                """, UUID.randomUUID());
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

    @ParameterizedTest
    @ValueSource(strings = {"benchmark_case_evidence", "benchmark_process_metrics"})
    void recoveryValidatesPublishedFilesAndRetriesTheAtomicHandoff(String interruptedTable) throws Exception {
        doThrow(new ProcessDeath()).doCallRealMethod().when(jdbc)
                .update(startsWith("INSERT INTO " + interruptedTable), any(Object[].class));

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

    @Test
    void h2CandidateClaimRetainsItsExistingRunAndUsesTheDatabaseDeadline() {
        jdbc.update("UPDATE runs SET status='CREATED' WHERE id=?", candidateId);
        jdbc.update("UPDATE benchmark_run_cases SET status='PREPARING',candidate_status='CREATED',dispatch_lease_until=clock_timestamp() WHERE id=?", caseId);
        var projects = mock(ProjectRepository.class);
        when(projects.lockById(projectId)).thenReturn(Optional.of(Project.builder().id(projectId).status(ProjectStatus.ACTIVE).build()));
        var dispatch = new OwnedBenchmarkDispatchRepository(jdbc, projects, new WorkerOwnerAdmissionService(registry), null);
        var item = dispatch.pending(owner.workerId()).getFirst();
        var claim = new TransactionTemplate(transactions).execute(ignored -> dispatch.claim(item, owner, null)).orElseThrow();
        assertEquals(candidateId, claim.candidateRunId());
        assertEquals("PREPARING", status());
        assertTrue(jdbc.queryForObject("SELECT dispatch_lease_until>clock_timestamp() FROM benchmark_run_cases WHERE id=?", Boolean.class, caseId));
    }

    @Test
    void reviewLogsDuringJudgingAndRetryDoNotInvalidateEitherRun() throws Exception {
        evidence.collectPending();
        var reference = Files.createDirectories(sourceRoot.resolve(".hgsdlc/.runtime/gate-review"));
        Files.writeString(reference.resolve("git-1.stdout.log"), "review before Judge");
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            var candidate = Files.createDirectories(candidateRoot.resolve(".hgsdlc/.runtime/gate-review"));
            Files.writeString(candidate.resolve("git-2.stderr.log"), "review during Judge");
            Files.writeString(reference.resolve("git-1.stdout.log"), "updated review");
            return validResult();
        });
        judgeService().tick();
        assertEquals("EVALUATED", status());
        Files.delete(reference.resolve("git-1.stdout.log"));
        retry();
        judgeService().tick();
        assertEquals(List.of("VALID", "VALID"), evaluationStatuses());
    }

    @Test
    void changedNodeArtifactStillInvalidatesTheJudgeResult() throws Exception {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            Files.writeString(candidateRoot.resolve(".hgsdlc/candidate.txt"), "changed after freeze");
            return validResult();
        });
        judgeService().tick();
        assertEquals("EVIDENCE_FAILED", status());
        assertTrue(errorMessage().contains("runtime differs for candidate"));
    }

    @Test
    void collectsWithoutCopiesAndJudgeCanEvaluateAndRetryUsingOriginalWorkspaces() throws Exception {
        evidence.collectPending();
        assertEquals("JUDGING", status());
        assertFalse(Files.exists(evidenceRoot.resolve("base")));
        assertFalse(Files.exists(evidenceRoot.resolve("challenger")));
        assertTrue(Files.isWritable(sourceRoot.resolve("app/tracked.txt")));
        List<String> prompts = new ArrayList<>();
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            var request = call.getArgument(0, AcpRuntimePort.NodeTurnRequest.class);
            assertEquals(evidenceRoot.resolve("judge"), request.runWorkspaceRoot());
            assertEquals(List.of(sourceRoot.toRealPath(), candidateRoot.toRealPath()), request.readOnlyRoots());
            assertEquals(RunLaunchSource.BENCHMARK, request.run().launchSource());
            String prompt = Files.readString(request.promptPath());
            assertTrue(prompt.contains("reference_absolute_path"));
            assertTrue(prompt.contains("candidate_absolute_path"));
            assertTrue(prompt.contains("authoritative"));
            prompts.add(prompt);
            return validResult();
        });
        judgeService().tick();
        assertEquals("EVALUATED", status());
        retry();
        judgeService().tick();
        assertEquals(List.of("VALID", "VALID"), evaluationStatuses());
        assertEquals(2, prompts.size());
        verifyNoInteractions(catalogSnapshots);
        assertEquals("reference edit\n", Files.readString(sourceRoot.resolve("app/tracked.txt")));
        assertEquals("candidate untracked\n", Files.readString(candidateRoot.resolve("app/new.txt")));
        verify(runs, never()).save(any());
    }

    @Test
    void retriesTransientCollectionFailureFromPreparationThroughEvaluation() {
        doThrow(new IllegalStateException("temporary fsck failure")).doAnswer(call -> {
            var manifest = json.readTree(jdbc.queryForObject("SELECT source_manifest_json FROM benchmark_run_cases WHERE id=?",
                    String.class, caseId));
            return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, json.convertValue(manifest, Map.class));
        }).when(sourceReader).inspect(any(), eq(List.of("app", "tests")), eq(owner));
        evidence.collectPending();
        assertEquals("EVIDENCE_FAILED", status());
        assertEquals("EVIDENCE_FAILED", errorCode());
        assertEquals("temporary fsck failure", errorMessage());
        assertEquals("NOT_RUN", judgeStatus());
        retry();
        assertEquals("EVIDENCE_PENDING", status());
        verifyNoInteractions(acp);
        assertEquals(0, count("benchmark_case_evidence"));
        evidence.collectPending();
        judgeService().tick();
        assertEquals("EVALUATED", status());
        assertEquals("HEALTHY", jdbc.queryForObject("SELECT availability_status FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        assertNull(errorMessage());
        assertNull(jdbc.queryForObject("SELECT health_reason FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, candidateId));
        verify(runs, never()).save(any());
        verify(acp).executeNodeTurn(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"benchmark_case_evidence", "benchmark_process_metrics"})
    void retryAfterPublishedFilesAndDatabaseFailureReusesFrozenEvidence(String failedTable) throws Exception {
        doThrow(new IllegalStateException("temporary evidence persistence failure")).doCallRealMethod().when(jdbc)
                .update(startsWith("INSERT INTO " + failedTable), any(Object[].class));
        evidence.collectPending();
        assertEquals("EVIDENCE_FAILED", status());
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
        Path manifest = evidenceRoot.resolve("judge/evidence-manifest.json");
        String frozen = Files.readString(manifest);
        retry();
        evidence.collectPending();
        evidence.collectPending();
        judgeService().tick();
        assertEquals("EVALUATED", status());
        assertEquals(frozen, Files.readString(manifest));
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
        assertEquals(1, count("benchmark_evaluations"));
    }

    @Test
    void unavailableJudgeInputBeforeAttemptPreservesPriorEvaluationAndLog() throws Exception {
        evidence.collectPending();
        judgeService().tick();
        assertEquals("EVALUATED", status());
        Path judge = evidenceRoot.resolve("judge");
        String frozen = Files.readString(judge.resolve("evidence-manifest.json"));
        Files.writeString(judge.resolve("attempt-1.stdout.log"), "previous attempt log");
        retry();
        Path offlineSource = sourceRoot.resolveSibling("temporarily-unavailable-source");
        Files.move(sourceRoot, offlineSource);
        try {
            judgeService().tick();
            assertEquals("EVIDENCE_FAILED", status());
            assertEquals("EVIDENCE_FAILED", errorCode());
            assertTrue(errorMessage().contains("Missing or redirected Judge directory"));
            assertEquals(errorMessage(), jdbc.queryForObject("SELECT health_reason FROM benchmark_run_cases WHERE id=?", String.class, caseId));
            assertEquals(List.of("VALID"), evaluationStatuses());
        } finally {
            Files.move(offlineSource, sourceRoot);
        }
        retry();
        evidence.collectPending();
        judgeService().tick();
        assertEquals("EVALUATED", status());
        assertEquals(List.of("VALID", "VALID"), evaluationStatuses());
        assertEquals("previous attempt log", Files.readString(judge.resolve("attempt-1.stdout.log")));
        assertEquals(frozen, Files.readString(judge.resolve("evidence-manifest.json")));
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"patches/app-base.patch", "process-metrics.json", "evidence-manifest.json"})
    void retryRejectsCorruptPublishedEvidenceWithoutOverwritingItOrLaunchingJudge(String file) throws Exception {
        evidence.collectPending();
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED' WHERE id=?", caseId);
        jdbc.update("UPDATE benchmark_runs SET status='COMPLETED' WHERE id=?", parentId);
        Path corrupted = evidenceRoot.resolve("judge").resolve(file);
        Files.writeString(corrupted, "corrupted evidence");
        retry();
        evidence.collectPending();
        judgeService().tick();
        assertEquals("EVIDENCE_FAILED", status());
        assertTrue(errorMessage().contains("Frozen evidence"));
        assertEquals("corrupted evidence", Files.readString(corrupted));
        assertEquals(0, count("benchmark_evaluations"));
        verifyNoInteractions(acp);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleCollectionTokenCannotPublishRecordsOrOverwriteNewerCase(boolean failOldWorker) {
        when(sourceReader.inspect(any(), eq(List.of("app", "tests")), eq(owner))).thenAnswer(call -> {
            jdbc.update("UPDATE benchmark_run_cases SET dispatch_token=?,status='EVIDENCE_PENDING',error_message=NULL WHERE id=?", UUID.randomUUID(), caseId);
            if (failOldWorker) throw new IllegalStateException("stale error");
            var manifest = json.readTree(jdbc.queryForObject("SELECT source_manifest_json FROM benchmark_run_cases WHERE id=?", String.class, caseId));
            return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, json.convertValue(manifest, Map.class));
        });
        evidence.collectPending();
        assertEquals("EVIDENCE_PENDING", status());
        assertNull(errorMessage());
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
    }

    @Test
    void liveEvidenceLeaseIsNotCollected() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_COLLECTING',dispatch_lease_until=clock_timestamp()+interval '10' minute WHERE id=?", caseId);
        evidence.collectPending();
        assertEquals("EVIDENCE_COLLECTING", status());
        assertEquals(0, count("benchmark_case_evidence"));
        verifyNoInteractions(sourceReader);
    }

    @Test
    void restartInterruptsOnlyExpiredJudgeAndPreservesAttemptHistory() {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenThrow(new ProcessDeath()).thenReturn(validResult());
        assertThrows(ProcessDeath.class, () -> judgeService().tick());
        judgeService().tick();
        assertEquals(List.of("RUNNING"), evaluationStatuses());
        expireClaim();
        judgeService().tick();
        judgeService().tick();
        assertEquals(List.of("INTERRUPTED", "VALID"), evaluationStatuses());
        assertEquals("EVALUATED", status());
        verify(acp, times(2)).executeNodeTurn(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lateOldJudgeCannotOverwriteInterruptedAttemptOrNewVerdict(boolean invalidOldResult) {
        evidence.collectPending();
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            if (first.getAndSet(false)) {
                expireClaim();
                var replacement = new WorkerRegistryRepository.Identity(owner.workerId(), UUID.randomUUID());
                jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), owner.workerId());
                var session = mock(WorkerRegistrationSession.class);
                when(session.identity()).thenReturn(replacement);
                when(session.acceptsWork()).thenReturn(true);
                judgeService(Runnable::run, session, new RunActivityRegistry()).tick();
                return invalidOldResult ? new AcpTurnResult("old", null, "end_turn", "not json") : validResult();
            }
            return validResult();
        });
        judgeService().tick();
        assertEquals(List.of("INTERRUPTED", "VALID"), evaluationStatuses());
        assertEquals("EVALUATED", status());
        assertEquals("VALID", judgeStatus());
        assertNull(jdbc.queryForObject("SELECT raw_response FROM benchmark_evaluations WHERE run_case_id=? AND attempt_no=1", String.class, caseId));
        verify(acp, times(2)).executeNodeTurn(any());
        verify(processes, times(2)).releaseBenchmarkSlot(caseId);
    }

    @Test
    void anotherSchedulerTickDoesNotStartOverlappingJudgeWhileLeaseIsLive() {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            judgeService().tick();
            return validResult();
        });
        judgeService().tick();
        assertEquals(List.of("VALID"), evaluationStatuses());
        verify(acp).executeNodeTurn(any());
    }

    @Test
    void queuedJudgeDoesNotStartAttemptUntilWorkerHasCapacityAndDuplicateTicksDoNotEnqueueAgain() {
        evidence.collectPending();
        List<Runnable> tasks = new ArrayList<>();
        var judge = judgeService(tasks::add);
        judge.tick();
        judge.tick();
        assertEquals(1, tasks.size());
        assertEquals("PENDING", judgeStatus());
        assertEquals(0, count("benchmark_evaluations"));
        verify(processes, never()).reserveBenchmarkSlot(any());
        when(processes.reserveBenchmarkSlot(any())).thenReturn(false);
        tasks.removeFirst().run();
        assertEquals("PENDING", judgeStatus());
        assertEquals(0, count("benchmark_evaluations"));
        verifyNoInteractions(acp);
        verify(processes, never()).releaseBenchmarkSlot(caseId);
        try (var cleanup = activities.tryBeginCleanup(caseId)) {
            assertNotNull(cleanup, "Failed capacity admission must release the writer permit");
        }
        when(processes.reserveBenchmarkSlot(any())).thenReturn(true);
        judge.tick();
        tasks.removeFirst().run();
        assertEquals("EVALUATED", status());
        assertEquals(1, count("benchmark_evaluations"));
        verify(acp).executeNodeTurn(argThat(request -> request.run().launchSource() == RunLaunchSource.BENCHMARK));
    }

    @Test
    void deniedWriterPermitDoesNotReserveCapacityOrCreateAttempt() {
        evidence.collectPending();
        var judge = judgeService();
        try (var cleanup = activities.tryBeginCleanup(caseId)) {
            assertNotNull(cleanup);
            judge.tick();
            assertEquals("PENDING", judgeStatus());
            assertEquals(0, count("benchmark_evaluations"));
            verify(processes, never()).reserveBenchmarkSlot(caseId);
            verify(processes, never()).releaseBenchmarkSlot(caseId);
            verifyNoInteractions(acp);
        }

        judge.tick();

        assertEquals(List.of("VALID"), evaluationStatuses());
        verify(processes).reserveBenchmarkSlot(caseId);
        verify(processes).releaseBenchmarkSlot(caseId);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reservesAndReleasesCapacityWithinWriterPermitAfterFinishingEvaluation(boolean executionError) {
        evidence.collectPending();
        when(processes.reserveBenchmarkSlot(caseId)).thenAnswer(call -> {
            assertNull(activities.tryBeginCleanup(caseId), "Writer permit must cover capacity reservation");
            return true;
        });
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            assertNull(activities.tryBeginCleanup(caseId), "Writer permit must cover ACP execution");
            assertEquals(List.of("RUNNING"), evaluationStatuses());
            if (executionError) throw new IllegalStateException("ACP execution failed");
            return validResult();
        });
        doAnswer(call -> {
            assertEquals(List.of("RUNNING"), evaluationStatuses(), "Stop must precede publication");
            return null;
        }).when(processes).stop(eq(caseId), anyString());
        String evaluationStatus = executionError ? "INVALID" : "VALID";
        doAnswer(call -> {
            assertNull(activities.tryBeginCleanup(caseId), "Writer permit must cover capacity release");
            assertEquals(List.of(evaluationStatus), evaluationStatuses());
            return null;
        }).when(processes).releaseBenchmarkSlot(caseId);

        judgeService().tick();

        assertEquals(executionError ? "EVALUATION_FAILED" : "EVALUATED", status());
        var order = inOrder(processes, acp);
        order.verify(processes).reserveBenchmarkSlot(caseId);
        order.verify(acp).executeNodeTurn(any());
        order.verify(processes).stop(eq(caseId), anyString());
        order.verify(processes).releaseBenchmarkSlot(caseId);
        verify(processes, times(1)).releaseBenchmarkSlot(caseId);
        try (var cleanup = activities.tryBeginCleanup(caseId)) {
            assertNotNull(cleanup);
        }
    }

    @Test
    void expiredClaimReleasesCapacityWithinWriterPermitWithoutPublishing() {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            expireClaim();
            return validResult();
        });
        doAnswer(call -> {
            assertNull(activities.tryBeginCleanup(caseId));
            assertEquals(List.of("RUNNING"), evaluationStatuses());
            return null;
        }).when(processes).releaseBenchmarkSlot(caseId);

        judgeService().tick();

        assertEquals("JUDGING", status());
        assertEquals(List.of("RUNNING"), evaluationStatuses());
        verify(processes).releaseBenchmarkSlot(caseId);
        try (var cleanup = activities.tryBeginCleanup(caseId)) {
            assertNotNull(cleanup);
        }
    }

    @Test
    void failingCapacityReleasePreservesExecutionAndReleaseErrors() {
        evidence.collectPending();
        var executionFailure = new RunWorkerUnavailableException("Task process cleanup failed");
        var releaseFailure = new IllegalStateException("Supervisor exit confirmation failed");
        when(acp.executeNodeTurn(any())).thenThrow(executionFailure);
        doThrow(releaseFailure).when(processes).releaseBenchmarkSlot(caseId);

        judgeService().tick();

        assertArrayEquals(new Throwable[]{releaseFailure}, executionFailure.getSuppressed());
        assertEquals(List.of("RUNNING"), evaluationStatuses());
        assertEquals("JUDGING", status());
        verify(processes).releaseBenchmarkSlot(caseId);
        try (var cleanup = activities.tryBeginCleanup(caseId)) {
            assertNotNull(cleanup, "Failed capacity release must still close the writer permit");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unconfirmedExitDoesNotPublishEvenWithValidResultFile(boolean cleanupThrows) {
        evidence.collectPending();
        UUID launch = UUID.randomUUID();
        Path resultFile = evidenceRoot.resolve("judge/attempt-1-result.json");
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            Files.writeString(resultFile, validResult().text());
            activities.holdForUnconfirmedProcess(caseId, launch);
            if (cleanupThrows) throw new RunWorkerUnavailableException("Task process cleanup failed");
            return validResult();
        });

        judgeService().tick();

        assertTrue(Files.isRegularFile(resultFile));
        assertTrue(activities.hasUnconfirmedProcesses(caseId));
        assertEquals("JUDGING", status());
        assertEquals("RUNNING", judgeStatus());
        assertEquals(List.of("RUNNING"), evaluationStatuses());
        assertNull(errorCode());
        assertNull(jdbc.queryForObject("SELECT raw_response FROM benchmark_evaluations WHERE run_case_id=?", String.class, caseId));
        verify(processes, never()).stop(eq(caseId), anyString());
        verify(processes).releaseBenchmarkSlot(caseId);
        expireClaim();
        judgeService().tick();
        assertEquals(List.of("RUNNING"), evaluationStatuses());
        verify(acp, times(1)).executeNodeTurn(any());
        verify(processes, times(1)).reserveBenchmarkSlot(caseId);
    }

    @Test
    void executorRejectionAndStaleQueuedJudgeDoNotProduceFailedAttempts() {
        evidence.collectPending();
        var rejected = judgeService(task -> { throw new java.util.concurrent.RejectedExecutionException(); });
        rejected.tick();
        assertEquals("PENDING", judgeStatus());
        assertEquals(0, count("benchmark_evaluations"));
        verifyNoInteractions(acp);
        List<Runnable> tasks = new ArrayList<>();
        var judge = judgeService(tasks::add);
        judge.tick();
        jdbc.update("UPDATE benchmark_run_cases SET status='CANCELLED' WHERE id=?", caseId);
        tasks.removeFirst().run();
        assertEquals("CANCELLED", status());
        assertEquals(0, count("benchmark_evaluations"));
        verify(processes).releaseBenchmarkSlot(caseId);
        verifyNoInteractions(acp);
    }

    private String errorCode() {
        return jdbc.queryForObject("SELECT error_code FROM benchmark_run_cases WHERE id=?", String.class, caseId);
    }

    private String errorMessage() {
        return jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases WHERE id=?", String.class, caseId);
    }

    private String judgeStatus() {
        return jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases WHERE id=?", String.class, caseId);
    }

    @AfterEach
    void closeDatabase() {
        if (jdbc != null) jdbc.execute("SHUTDOWN");
    }

    private AcpTurnResult validResult() {
        return new AcpTurnResult("session", null, "end_turn", """
                {"reference":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0},
                 "challenger":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0,
                  "verdict":"PASS","summary":"Equivalent","findings":[]}}
                """);
    }

    private OwnedBenchmarkJudge judgeService(TaskExecutor executor) {
        return judgeService(executor, registration, activities);
    }

    private OwnedBenchmarkJudge judgeService(TaskExecutor executor, WorkerRegistrationSession session, RunActivityRegistry writers) {
        var repo = new OwnedBenchmarkJudgeRepository(jdbc, new WorkerOwnerAdmissionService(registry));
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(transactions);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(repo);
        proxy.addAdvice(advice);
        return new OwnedBenchmarkJudge(session, writers, (OwnedBenchmarkJudgeRepository) proxy.getProxy(),
                new BenchmarkWorkDispatcher(executor, settings), processes, judgeOperations);
    }

    private OwnedBenchmarkJudge judgeService() {
        return judgeService(Runnable::run);
    }

    private void retry() {
        var retry = new BenchmarkJudgeRetry(jdbc, ownership);
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> retry.retry(caseId));
    }

    private List<String> evaluationStatuses() {
        return jdbc.queryForList("SELECT status FROM benchmark_evaluations WHERE run_case_id=? ORDER BY attempt_no", String.class, caseId);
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

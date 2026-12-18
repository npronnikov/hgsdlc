package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;
import ru.hgd.sdlc.application.execution.service.WorkerOwnerAdmissionService;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.support.BenchmarkCandidateWorkspace;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ValidationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceRunsService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.service.PreparedRunCreation;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunCheckoutPlan;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionResult;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
class WorkerBenchmarkPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;

    @TempDir Path temp;

    private Path workspace;
    private final UUID project = UUID.randomUUID();
    private final UUID basketId = UUID.randomUUID();
    private final UUID benchmark = UUID.randomUUID();
    private final UUID source = UUID.randomUUID();
    private final UUID basketCase = UUID.randomUUID();
    private final UUID incarnation = UUID.randomUUID();
    private final String workerId = "benchmark-owner-" + incarnation;
    private final BenchmarkBasketService baskets = mock(BenchmarkBasketService.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ProcessExecutionPort processes = mock(ProcessExecutionPort.class);
    private final WorkerRegistrationSession worker = mock(WorkerRegistrationSession.class);
    private final FlowVersion referenceFlow = FlowVersion.builder().id(UUID.randomUUID()).flowId("reference")
            .canonicalName("reference@1").status(FlowStatus.PUBLISHED).flowYaml("yaml")
            .checksum(ChecksumUtil.sha256("yaml")).codingAgent("qwen").build();
    private final FlowVersion challengerFlow = FlowVersion.builder().id(UUID.randomUUID()).flowId("challenger")
            .canonicalName("challenger@1").status(FlowStatus.DRAFT).flowYaml("yaml")
            .checksum(ChecksumUtil.sha256("yaml")).codingAgent("qwen").build();
    private CatalogExecutionSnapshots catalogSnapshots;
    private final List<AcpModelInfo> availableModels = new java.util.ArrayList<>(List.of(
            new AcpModelInfo("model", "Model", ""), new AcpModelInfo("candidate-a", "Candidate A", ""),
            new AcpModelInfo("candidate-b", "Candidate B", "")));

    @BeforeAll
    static void migrate() throws Exception {
        var ds = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = new JdbcTemplate(ds);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(ds));
        WorkerSchemaTestDatabase.migrate(ds);
    }

    @BeforeEach
    void seed() throws IOException {
        workspace = temp.toRealPath();
        var team = UUID.randomUUID();
        var provider = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                team, "Benchmark team " + team);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())
                """, provider, "Benchmark test SCM " + provider);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, project, "Benchmark test " + project, team, provider);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key,settings_applied_revision)
                VALUES (?,?,'http://worker.invalid','READY',now(),4,?,'local',0)
                """, workerId, incarnation, workspace.toString());
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,current_node_id,
                    feature_request,created_by,created_at,work_branch,gate_mode,launch_source,workspace_root,worker_id)
                VALUES (?,?,'main','reference@1','{}','COMPLETED','done','test','actor',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, source, project, "bench-" + source, workspace.resolve("runs").resolve(source.toString()).toString(), workerId);
        jdbc.update("""
                INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json,
                    created_by, created_at, updated_at)
                VALUES (?,?,'reference@1','["api"]','actor',now(),now())
                """, basketId, project);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','actor',now(),now())
                """, benchmark, project, basketId);
        jdbc.update("""
                INSERT INTO benchmark_basket_cases(id,basket_id,source_run_id,source_run_uuid,source_snapshot_hash,
                    source_manifest_json,feature_request,checked_at,health_status,created_at)
                VALUES (?,?,?,?,repeat('a',64),'{}','test',now(),'HEALTHY',now())
                """, basketCase, basketId, source, source);
        when(baskets.get(basketId)).thenReturn(new BenchmarkBasketService.Basket(basketId, project, "reference@1",
                List.of("api"), 0, List.of(new BenchmarkBasketService.BasketCase(basketCase, source,
                        "test", "HEALTHY", null, Instant.now()))));
        mockHealthySource(source, new Identity(workerId, incarnation));
        when(runs.findByIdForUpdate(source)).thenReturn(Optional.of(sourceRun()));
        when(runs.findById(source)).thenReturn(Optional.of(sourceRun()));
        when(worker.identity()).thenReturn(new Identity(workerId, incarnation));
        when(worker.acceptsWork()).thenReturn(true);
    }

    @Test
    void keepsTheSourceOwnerWhenTheSourceRunIsRemoved() {
        var service = service();
        var created = launch(service);

        assertThat(created.cases()).hasSize(1);
        assertThat(jdbc.queryForObject("""
                SELECT worker_id FROM benchmark_run_cases WHERE benchmark_run_id=?
                """, String.class, created.id())).isEqualTo(workerId);

        jdbc.update("DELETE FROM runs WHERE id=?", source);
        var persisted = jdbc.queryForMap("""
                SELECT worker_id, source_run_id, source_run_uuid FROM benchmark_run_cases WHERE benchmark_run_id=?
                """, created.id());
        assertThat(persisted).containsEntry("worker_id", workerId)
                .containsEntry("source_run_id", null).containsEntry("source_run_uuid", source);
    }

    @Test
    void registrySelectsOnlyAuthorizedProjectAndAggregatesActualRuns() {
        var runService = service();
        var definitionService = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), baskets, runService);
        assertThat(definitionService.registry(List.of(project))).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(benchmark);
            assertThat(row.basketCaseCount()).isEqualTo(1);
            assertThat(row.runCount()).isZero();
            assertThat(row.lastRunStatus()).isNull();
        });
        var created = launch(runService);
        jdbc.update("UPDATE benchmark_run_cases SET status='ASSISTANCE_REQUIRED', health_checked_at=now() WHERE benchmark_run_id=?", created.id());
        assertThat(definitionService.registry(List.of(project))).singleElement().satisfies(row -> {
            assertThat(row.runCount()).isEqualTo(1);
            assertThat(row.runCaseCount()).isEqualTo(1);
            assertThat(row.assistanceRequiredRunCount()).isEqualTo(1);
            assertThat(row.latestHealthCheck()).isNotNull();
            assertThat(row.lastRunStatus()).isEqualTo(created.status());
        });
        assertThat(definitionService.registry(List.of(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void anUnavailableSecondOwnerPreventsAnyCaseAdmission() {
        var foreign = UUID.randomUUID();
        var foreignOwner = "other-" + incarnation;
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key,settings_applied_revision)
                VALUES (?,?,'http://other.invalid','UNREACHABLE',now(),4,'/foreign/workspace','local',0)
                """, foreignOwner, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                VALUES (?,?,'main','reference@1','{}','COMPLETED','done','test','actor',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?)
                """, foreign, project, "bench-" + foreign, foreignOwner);
        var original = baskets.get(basketId);
        when(baskets.get(basketId)).thenReturn(new BenchmarkBasketService.Basket(basketId, project, "reference@1",
                List.of("api"), 0, List.of(original.cases().getFirst(),
                        new BenchmarkBasketService.BasketCase(UUID.randomUUID(), foreign,
                                "other", "HEALTHY", null, Instant.now()))));
        var service = service();

        assertThatThrownBy(() -> launch(service))
                .isInstanceOf(RunWorkerUnavailableException.class);
        assertNoLaunch();
        verify(baskets).checkSource(any(Source.class), eq(List.of("api")),
                eq(new Identity(workerId, incarnation)), isNull());
        verify(baskets, times(1)).checkSource(any(), any(), any(), any());
        verifyNoInteractions(processes);
    }

    @Test
    void splitLaunchKeepsEachCaseOnItsOwnWorker() {
        var second = addSecondSource();
        var service = service();

        var created = launch(service);

        assertThat(jdbc.queryForList("""
                SELECT worker_id FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal
                """, String.class, created.id())).containsExactly(workerId, second.workerId());
        verifyNoInteractions(processes);
    }

    @Test
    void projectLockPermissionDeniedFailsOnlyTheOwnedUnstartedCase() {
        addSecondSource();
        var created = launch(service());
        jdbc.execute("CREATE ROLE benchmark_readonly_project");
        jdbc.execute("GRANT SELECT ON projects TO benchmark_readonly_project");
        var projects = projectRepository();
        doAnswer(call -> {
            jdbc.execute("SET LOCAL ROLE benchmark_readonly_project");
            return projectRow(" FOR NO KEY UPDATE");
        }).when(projects).lockById(project);
        var dispatch = new OwnedBenchmarkDispatchRepository(jdbc, projects,
                new WorkerOwnerAdmissionService(currentRegistry()), mock(OwnedRunWorkspaceTxService.class));
        var preparation = mock(RunCreationPreparationService.class);
        when(preparation.prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class))).thenReturn(candidateCreation(UUID.randomUUID()));
        var dispatcher = dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class));

        dispatcher.tick();
        dispatcher.tick();

        var cases = jdbc.queryForList("""
                SELECT status,error_code,error_message,candidate_run_id FROM benchmark_run_cases
                WHERE benchmark_run_id=? ORDER BY ordinal
                """, created.id());
        assertThat(cases.getFirst()).containsEntry("status", "FAILED").containsEntry("error_code", "PREPARATION_FAILED")
                .containsEntry("error_message", "The worker database role lacks permission to prepare this benchmark candidate")
                .containsEntry("candidate_run_id", null);
        assertThat(cases.getLast()).containsEntry("status", "PENDING").containsEntry("error_code", null);
        verify(preparation).prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void archiveRejectsFreshLaunchBeforeSavingAnyParentOrCase(boolean alreadyArchived) throws Exception {
        var json = new ObjectMapper();
        jdbc.update("UPDATE benchmarks SET config_json=? WHERE id=?", json.writeValueAsString(config()), benchmark);
        var definitions = new BenchmarkDefinitionService(jdbc, json, baskets, service());
        definitions.configureLaunchTransaction(transaction.getTransactionManager());
        var local = new Identity(workerId, incarnation);
        if (alreadyArchived) {
            setProjectStatus(ProjectStatus.ARCHIVED);
        } else {
            when(baskets.checkSource(any(Source.class), eq(List.of("api")), eq(local), isNull()))
                    .thenAnswer(call -> {
                        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                        setProjectStatus(ProjectStatus.ARCHIVED);
                        return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of());
                    });
        }

        assertThatThrownBy(() -> definitions.launch(benchmark, 0, 0, "actor"))
                .isInstanceOf(ProjectArchivedException.class)
                .hasMessage("Project is archived and cannot be launched: " + project);
        assertNoLaunch();
        if (alreadyArchived) {
            verify(baskets, never()).checkSource(any(), any(), any(), any());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void archiveBeforeCandidatePreparationOrClaimCancelsUnstartedCasesOnBothWorkers(boolean beforePreparation) {
        var second = addSecondSource();
        var created = launch(service());
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var preparation = mock(RunCreationPreparationService.class);
        if (beforePreparation) {
            useRealPreparation(preparation);
            setProjectStatus(ProjectStatus.ARCHIVED);
        } else {
            var candidate = UUID.randomUUID();
            when(preparation.prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class))).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                setProjectStatus(ProjectStatus.ARCHIVED);
                return candidateCreation(candidate);
            });
        }
        jdbc.update("""
                UPDATE benchmark_run_cases SET dispatch_token=?, dispatch_lease_until=clock_timestamp() + interval '1 hour'
                WHERE benchmark_run_id=? AND worker_id=?
                """, UUID.randomUUID(), created.id(), second.workerId());
        var dispatcher = dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class));

        dispatcher.tick();

        var closed = jdbc.queryForList("""
                SELECT status,error_code,error_message,candidate_run_id,candidate_run_uuid,
                    dispatch_token,dispatch_lease_until,finished_at FROM benchmark_run_cases
                WHERE benchmark_run_id=? ORDER BY ordinal
                """, created.id());
        assertThat(closed).hasSize(2).allSatisfy(item -> {
            assertThat(item).containsEntry("status", "CANCELLED").containsEntry("error_code", "PROJECT_ARCHIVED")
                    .containsEntry("error_message", "Project was archived")
                    .containsEntry("candidate_run_id", null).containsEntry("candidate_run_uuid", null)
                    .containsEntry("dispatch_token", null).containsEntry("dispatch_lease_until", null);
            assertThat(item.get("finished_at")).isNotNull();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE project_id=? AND launch_source='BENCHMARK'",
                Integer.class, project)).isZero();
        var parent = jdbc.queryForMap("SELECT status,finished_at,resource_version FROM benchmark_runs WHERE id=?", created.id());
        assertThat(parent).containsEntry("status", "CANCELLED");
        assertThat(parent.get("finished_at")).isNotNull();
        transaction.executeWithoutResult(ignored -> dispatch.finishParentIfTerminal(created.id()));
        assertThat(jdbc.queryForMap("SELECT status,finished_at,resource_version FROM benchmark_runs WHERE id=?", created.id()))
                .isEqualTo(parent);
    }

    @Test
    void archivePreservesAnExistingCandidateThroughJudgeCompletion() {
        var second = addSecondSource();
        var service = service();
        var created = launch(service);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var owner = new Identity(workerId, incarnation);
        var item = dispatch.pending(workerId).getFirst();
        var candidate = UUID.randomUUID();
        transaction.execute(status -> dispatch.claim(item, owner, candidateCreation(candidate))).orElseThrow();
        jdbc.update("UPDATE runs SET status='COMPLETED' WHERE id=?", candidate);
        jdbc.update("""
                UPDATE benchmark_run_cases SET status='JUDGING', candidate_status='COMPLETED', judge_status='PENDING'
                WHERE id=?
                """, item.id());
        setProjectStatus(ProjectStatus.ARCHIVED);
        when(worker.identity()).thenReturn(second);
        var preparation = mock(RunCreationPreparationService.class);
        useRealPreparation(preparation);

        dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class)).tick();

        assertThat(jdbc.queryForList("""
                SELECT status FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal
                """, String.class, created.id())).containsExactly("JUDGING", "CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("RUNNING");
        var judge = new OwnedBenchmarkJudgeRepository(jdbc,
                new WorkerOwnerAdmissionService(currentRegistry()));
        var pending = judge.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> judge.claim(pending, owner)).orElseThrow();
        var attempt = transaction.execute(ignored -> judge.startAttempt(claim));
        transaction.executeWithoutResult(ignored -> judge.finish(claim, attempt,
                new BenchmarkJudgeResult("{}", null, "{\"verdict\":\"PASS\"}", null)));

        var json = new ObjectMapper();
        var reports = new BenchmarkReportPublication(jdbc, json, new BenchmarkRunQueries(jdbc, json), transaction.getTransactionManager(),
                new BenchmarkJudgeDefaults(json));
        transaction.executeWithoutResult(status -> reports.compareIfChanged(created.id()));
        var report = reports.get(created.id());
        assertThat(report.run().status()).isEqualTo("COMPLETED");
        assertThat(report.run().cases().getLast().errorCode()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(report.summary().path("comparable_cases").asInt()).isEqualTo(1);
        assertThat(report.summary().path("total_cases").asInt()).isEqualTo(2);
        assertThat(report.evaluations()).singleElement().satisfies(evaluation -> {
            assertThat(evaluation.id()).isEqualTo(attempt.id());
            assertThat(evaluation.status()).isEqualTo("VALID");
        });
    }

    @Test
    void restoredProjectAllowsTheNextDispatchAfterArchivedRejection() {
        var created = launch(service());
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var preparation = mock(RunCreationPreparationService.class);
        useRealPreparation(preparation);
        setProjectStatus(ProjectStatus.ARCHIVED);
        doAnswer(call -> {
            try {
                return call.callRealMethod();
            } catch (ProjectArchivedException archived) {
                setProjectStatus(ProjectStatus.ACTIVE);
                throw archived;
            }
        }).when(preparation).prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class));
        var dispatcher = dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class));

        dispatcher.tick();
        var item = dispatch.pending(workerId).getFirst();
        assertThat(item.benchmarkRunId()).isEqualTo(created.id());
        assertThat(item.candidateRunId()).isNull();

        var candidate = UUID.randomUUID();
        doReturn(candidateCreation(candidate)).when(preparation).prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class));
        dispatcher.tick();
        assertThat(jdbc.queryForMap("SELECT status,candidate_run_id,error_code FROM benchmark_run_cases WHERE id=?",
                item.id())).containsEntry("status", "PREPARING").containsEntry("candidate_run_id", candidate)
                .containsEntry("error_code", null);
    }

    @Test
    void staleGenerationCannotCancelArchivedCases() {
        var created = launch(service());
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var preparation = mock(RunCreationPreparationService.class);
        useRealPreparation(preparation);
        setProjectStatus(ProjectStatus.ARCHIVED);
        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
        var dispatcher = dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class));

        dispatcher.tick();
        assertThat(dispatch.pending(workerId)).hasSize(1);

        when(worker.identity()).thenReturn(replacement);
        dispatcher.tick();
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("CANCELLED");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            false | {
            true | {
            false | {"repository_aliases":["api"],"external_gate_bindings":{"step":{}}}
            false | {"repository_aliases":["api"]} {
            """)
    void invalidFrozenConfigurationFailsOnlyTheSelectedCase(boolean candidateCreated, String frozenConfig) {
        addSecondSource();
        var created = launch(service());
        var candidate = candidateCreated ? UUID.randomUUID() : null;
        var state = mock(OwnedRunWorkspaceTxService.class);
        var dispatch = candidateDispatch(state);
        if (candidateCreated) {
            var item = dispatch.pending(workerId).getFirst();
            var owner = new Identity(workerId, incarnation);
            var claim = transaction.execute(status -> dispatch.claim(item, owner, candidateCreation(candidate))).orElseThrow();
            expire(claim);
            when(runs.findById(candidate)).thenReturn(Optional.of(RunEntity.builder().id(candidate)
                    .currentNodeId("done").status(RunStatus.CREATED).build()));
            when(state.failOwnedWorkspacePreparation(any(), eq("BENCHMARK_PREPARATION_FAILED"), any())).thenAnswer(call ->
                    jdbc.update("UPDATE runs SET status='FAILED' WHERE id=? AND status='CREATED'", candidate) == 1);
        }
        jdbc.update("UPDATE benchmark_runs SET config_json=? WHERE id=?", frozenConfig, created.id());
        var preparation = mock(RunCreationPreparationService.class);

        dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class)).tick();

        var cases = jdbc.queryForList("""
                SELECT status,error_code,candidate_run_id,candidate_run_uuid,candidate_status FROM benchmark_run_cases
                WHERE benchmark_run_id=? ORDER BY ordinal
                """, created.id());
        assertThat(cases.getFirst()).containsEntry("status", "FAILED").containsEntry("error_code", "PREPARATION_FAILED")
                .containsEntry("candidate_run_id", candidate).containsEntry("candidate_run_uuid", candidate)
                .containsEntry("candidate_status", candidateCreated ? "FAILED" : null);
        assertThat(cases.getLast()).containsEntry("status", "PENDING").containsEntry("error_code", null);
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("RUNNING");
        verifyNoInteractions(preparation);
    }

    private Identity addSecondSource() {
        var secondSource = UUID.randomUUID();
        var secondCase = UUID.randomUUID();
        var secondWorker = "second-" + incarnation;
        var secondIdentity = new Identity(secondWorker, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key,settings_applied_revision)
                VALUES (?,?,'http://second.invalid','READY',now(),4,'/second/workspace','local',0)
                """, secondWorker, secondIdentity.incarnationId());
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                VALUES (?,?,'main','reference@1','{}','COMPLETED','done','test','actor',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?)
                """, secondSource, project, "bench-" + secondSource, secondWorker);
        jdbc.update("""
                INSERT INTO benchmark_basket_cases(id,basket_id,source_run_id,source_run_uuid,source_snapshot_hash,
                    source_manifest_json,feature_request,checked_at,health_status,created_at)
                VALUES (?,?,?,?,repeat('b',64),'{}','second',now(),'HEALTHY',now())
                """, secondCase, basketId, secondSource, secondSource);
        var original = baskets.get(basketId);
        when(baskets.get(basketId)).thenReturn(new BenchmarkBasketService.Basket(basketId, project, "reference@1",
                List.of("api"), 0, List.of(original.cases().getFirst(),
                        new BenchmarkBasketService.BasketCase(secondCase, secondSource,
                                "second", "HEALTHY", null, Instant.now()))));
        var second = RunEntity.builder().id(secondSource).status(RunStatus.COMPLETED).flowSnapshotJson("{}").build();
        when(runs.findById(secondSource)).thenReturn(Optional.of(second));
        when(runs.findByIdForUpdate(secondSource)).thenReturn(Optional.of(second));
        mockHealthySource(secondSource, secondIdentity);
        return secondIdentity;
    }

    @Test
    void apiWithoutAnOwnerTransportCannotProbeTheLocalWorkspace() {
        var service = new BenchmarkBasketService(jdbc, new BenchmarkSourceRunsService(runs, mock(RunRepositoryRepository.class)),
                new ObjectMapper(), ownership());

        assertThatThrownBy(() -> service.health(source, List.of("api")))
                .isInstanceOf(RunWorkerUnavailableException.class);
        verifyNoInteractions(processes);
    }

    @Test
    void sourceHealthRunsManagedGitOnlyInTheRegisteredWorkspace() throws IOException {
        var runRoot = Files.createDirectories(workspace.resolve("runs").resolve(source.toString()));
        Files.createDirectory(runRoot.resolve(".hgsdlc"));
        var repo = Files.createDirectory(runRoot.resolve("api"));
        Files.createDirectory(repo.resolve(".git"));
        var repositories = mock(RunRepositoryRepository.class);
        var sha = "a".repeat(40);
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(source))
                .thenReturn(List.of(RunRepositoryEntity.builder().alias("api").baseHeadSha(sha).build()));
        when(processes.execute(any())).thenAnswer(call -> {
            ProcessExecutionRequest command = call.getArgument(0);
            assertThat(command.runId()).isEqualTo(source);
            assertThat(command.workingDirectory()).isEqualTo(repo);
            var arguments = command.command();
            var value = arguments.contains("--is-shallow-repository") ? "false" : sha;
            return new ProcessExecutionResult(0, value, "", null, null);
        });
        var ownership = ownership();
        var service = new BenchmarkBasketService(jdbc, new BenchmarkSourceRunsService(runs, repositories), new ObjectMapper(), ownership);
        var workspaceAccess = new BenchmarkSourceWorkspace(ownership, worker, paths(), processes);
        var authorization = mock(ru.hgd.sdlc.application.project.port.in.ProjectAccess.class);
        var users = mock(UserRepository.class);
        var actor = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.FLOW_CONFIGURATOR).enabled(true).build();
        var run = sourceRun();
        run.setProjectId(project);
        run.setLaunchSource(RunLaunchSource.RUN_CONSOLE);
        when(runs.findById(source)).thenReturn(Optional.of(run));
        when(users.findById(actor.getId())).thenReturn(Optional.of(actor));
        var inspector = new BenchmarkSourceInspector(new BenchmarkSourceRunsService(runs, repositories),
                new BenchmarkSourceAccess(authorization, users), workspaceAccess);
        service.setLocalSourceReader(inspector);

        var owner = new Identity(workerId, incarnation);
        var aliases = List.of("api");
        var version = run.getResourceVersion();
        assertThat(service.health(source, aliases).status()).isEqualTo("HEALTHY");
        assertThat(inspector.inspectOwnedSource(source, owner, version, aliases, actor).status()).isEqualTo("HEALTHY");
        verify(authorization).requireProjectView(project, actor);

        assertThatThrownBy(() -> inspector.inspectOwnedSource(source, owner, version + 1, aliases, actor))
                .isInstanceOf(ConflictException.class);
        when(users.findById(actor.getId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> inspector.inspectOwnedSource(source, owner, version, aliases, actor))
                .isInstanceOf(ForbiddenException.class);

        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", UUID.randomUUID(), workerId);
        assertThatThrownBy(() -> service.health(source, aliases)).isInstanceOf(RunWorkerUnavailableException.class);
        verify(processes, times(10)).execute(any());
    }

    @Test
    void restartBetweenInspectionAndAdmissionDoesNotCreateACase() {
        var service = service();
        var prepared = service.prepareOwnedCases(basketId, 0, config(), null);
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", UUID.randomUUID(), workerId);

        assertThatThrownBy(() -> commitLaunch(service, prepared)).isInstanceOf(RunWorkerUnavailableException.class);
        assertNoLaunch();
    }

    @Test
    void replacementClaimReusesCandidateAndRejectsLateTokenAndIncarnation() {
        var benchmarkRun = launch(service());
        var state = mock(OwnedRunWorkspaceTxService.class);
        var dispatch = candidateDispatch(state);
        var originalOwner = new Identity(workerId, incarnation);
        var item = dispatch.pending(workerId).getFirst();
        assertThat(dispatch.pending("another-worker")).isEmpty();

        var candidate = UUID.randomUUID();
        var creation = candidateCreation(candidate);
        var first = transaction.execute(status -> dispatch.claim(item, originalOwner, creation)).orElseThrow();
        assertThat(first.candidateRunId()).isEqualTo(candidate);
        assertThat(jdbc.queryForMap("""
                SELECT candidate_run_id,candidate_run_uuid,worker_id,status FROM benchmark_run_cases WHERE id=?
                """, first.caseId())).containsEntry("candidate_run_id", candidate)
                .containsEntry("candidate_run_uuid", candidate).containsEntry("worker_id", workerId)
                .containsEntry("status", "PREPARING");

        var manifest = new RunWorkspaceManifest(1, new RunCheckoutPlan(1, candidate, workerId,
                Map.of("api", "a".repeat(40))), List.of(), Map.of());
        var beforeRestart = new RunWork(candidate, workerId, incarnation, 0, "done", null);
        assertThat(dispatch.isCurrent(first, beforeRestart)).isTrue();
        assertThat(dispatch.pending(workerId)).isEmpty();
        assertThat(transaction.execute(status -> dispatch.claim(item, originalOwner, null)).isEmpty()).isTrue();
        setProjectStatus(ProjectStatus.ARCHIVED);
        expire(first);
        var second = transaction.execute(status -> dispatch.claim(item, originalOwner, null)).orElseThrow();
        assertThat(second.candidateRunId()).isEqualTo(candidate);
        assertThat(second.token()).isNotEqualTo(first.token());
        assertThat(transaction.execute(status -> dispatch.ready(first, beforeRestart, manifest)).booleanValue()).isFalse();
        assertThat(dispatch.isCurrent(first, beforeRestart)).isFalse();

        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
        assertThat(transaction.execute(status -> dispatch.ready(second, beforeRestart, manifest)).booleanValue()).isFalse();
        verifyNoInteractions(state);
        expire(second);
        var third = transaction.execute(status -> dispatch.claim(item, replacement, null)).orElseThrow();
        assertThat(third.candidateRunId()).isEqualTo(candidate);
        var work = new RunWork(candidate, workerId, replacement.incarnationId(), 0, "done", null);

        when(state.publishBenchmarkWorkspaceReady(work, manifest)).thenAnswer(call -> {
            jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=?", candidate);
            expire(third);
            return true;
        }).thenAnswer(call -> {
            jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=?", candidate);
            return true;
        });
        assertThatThrownBy(() -> transaction.execute(status -> dispatch.ready(third, work, manifest)))
                .isInstanceOf(RunWorkerUnavailableException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, candidate))
                .isEqualTo("CREATED");

        assertThat(transaction.execute(status -> dispatch.ready(third, work, manifest)).booleanValue()).isTrue();
        assertThat(jdbc.queryForList("""
                SELECT run.id FROM runs run JOIN benchmark_run_cases c ON c.candidate_run_id=run.id
                WHERE c.benchmark_run_id=? AND c.status='RUNNING' AND run.status='QUEUED'
                """, UUID.class, benchmarkRun.id())).containsExactly(candidate);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE project_id=? AND launch_source='BENCHMARK'",
                Integer.class, project)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void candidateCheckoutFailureRequiresTheCurrentClaim(boolean expireLease) throws IOException {
        var benchmarkRun = launch(service());
        var state = mock(OwnedRunWorkspaceTxService.class);
        var dispatch = candidateDispatch(state);
        var owner = new Identity(workerId, incarnation);
        var item = dispatch.pending(workerId).getFirst();
        var candidate = UUID.randomUUID();
        var claim = transaction.execute(status -> dispatch.claim(item, owner, candidateCreation(candidate))).orElseThrow();
        expire(claim);
        when(runs.findById(candidate)).thenReturn(Optional.of(RunEntity.builder().id(candidate)
                .currentNodeId("done").status(RunStatus.CREATED).build()));
        var checkout = mock(OwnedBenchmarkCheckout.class);
        when(checkout.prepare(eq(owner), any(), any(), any(), any(), any())).thenAnswer(call -> {
            if (expireLease) {
                expire(claim);
            }
            throw new IOException("Source Run workspace changed: frozen base differs");
        });
        var settings = mock(SettingsService.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        var dispatcher = new OwnedBenchmarkDispatcher(worker, mock(OwnedRunDispatcher.class), new RunActivityRegistry(),
                dispatch, new BenchmarkWorkDispatcher(Runnable::run, settings), new BenchmarkSourceRunsService(runs, null),
                mock(RunCreationPreparationService.class), checkout, mock(BenchmarkCandidateWorkspace.class),
                new ObjectMapper().findAndRegisterModules(), catalogSnapshots);
        var work = new RunWork(candidate, workerId, incarnation, 0, "done", null);
        when(state.failOwnedWorkspacePreparation(eq(work), eq("BENCHMARK_PREPARATION_FAILED"), any())).thenAnswer(call ->
                jdbc.update("UPDATE runs SET status='FAILED' WHERE id=? AND status='CREATED'", candidate) == 1);

        transaction.executeWithoutResult(ignored -> dispatcher.tick());

        verify(checkout).prepare(eq(owner), any(), any(), any(), any(), any());
        var stored = jdbc.queryForMap("""
                SELECT status,candidate_status,error_code,dispatch_token,dispatch_lease_until,finished_at
                FROM benchmark_run_cases WHERE id=?
                """, item.id());
        if (expireLease) {
            assertThat(stored).containsEntry("status", "PREPARING").containsEntry("error_code", null);
            verifyNoInteractions(state);
        } else {
            assertThat(stored).containsEntry("status", "FAILED").containsEntry("candidate_status", "FAILED")
                    .containsEntry("error_code", "PREPARATION_FAILED").containsEntry("dispatch_token", null)
                    .containsEntry("dispatch_lease_until", null);
            assertThat(stored.get("finished_at")).isNotNull();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, candidate))
                .isEqualTo(expireLease ? "CREATED" : "FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, benchmarkRun.id()))
                .isEqualTo(expireLease ? "RUNNING" : "COMPLETED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PREPARING", "EVIDENCE_COLLECTING", "JUDGING"})
    void operatorShutdownClosesOnlyOwnedCasesAfterTheirCandidateStops(String stage) {
        var created = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var candidate = UUID.randomUUID();
        var item = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> dispatch.claim(item, owner, candidateCreation(candidate))).orElseThrow();
        var named = new NamedParameterJdbcTemplate(jdbc);
        var registry = currentRegistry();
        var shutdown = new OwnedBenchmarkShutdownRepository(named, registry::lockOperatorShutdown);
        var other = new Identity("shutdown-sibling-" + incarnation, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key) VALUES (?,?,'http://other.invalid','READY',now(),4,
                    '/another/workspace','local')
                """, other.workerId(), other.incarnationId());
        UUID sibling = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,availability_status,worker_id)
                VALUES (?,?,2,?,'{}','sibling','RUNNING','HEALTHY',?)
                """, sibling, created.id(), UUID.randomUUID(), other.workerId());

        assertThat(registry.requestOperatorShutdown(owner, "operator", java.time.Duration.ofMinutes(2))).isTrue();
        assertThat(shutdown.findReadyToCancel(owner, 100)).isEmpty();
        jdbc.update("UPDATE runs SET status=? WHERE id=?",
                "PREPARING".equals(stage) ? "CANCELLED" : "COMPLETED", candidate);
        jdbc.update("UPDATE benchmark_run_cases SET status=?, judge_status=? WHERE id=?",
                stage, "JUDGING".equals(stage) ? "RUNNING" : null, claim.caseId());
        if ("JUDGING".equals(stage)) {
            jdbc.update("""
                    INSERT INTO benchmark_evaluations(id, run_case_id, judge_config_id, attempt_no, status,
                        schema_hash, model, instruction_hash, skills_json, subagents_json, created_at)
                    SELECT ?, ?, b.judge_config_id, 1, 'RUNNING', repeat('a',64), 'test', repeat('b',64), '[]', '[]', now()
                    FROM benchmark_runs b WHERE b.id=?
                    """, UUID.randomUUID(), claim.caseId(), created.id());
        }

        var ready = shutdown.findReadyToCancel(owner, 100);
        assertThat(ready).containsExactly(new OwnedBenchmarkShutdownRepository.Case(claim.caseId(), created.id()));
        transaction.executeWithoutResult(ignored -> shutdown.cancel(new Identity(owner.workerId(), UUID.randomUUID()),
                ready.getFirst()));
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, claim.caseId()))
                .isEqualTo(stage);
        transaction.executeWithoutResult(ignored -> shutdown.cancel(owner, ready.getFirst()));
        assertThat(jdbc.queryForMap("""
                SELECT status, error_code, dispatch_token, dispatch_lease_until FROM benchmark_run_cases WHERE id=?
                """, claim.caseId())).containsEntry("status", "CANCELLED")
                .containsEntry("error_code", "WORKER_OPERATOR_SHUTDOWN")
                .containsEntry("dispatch_token", null).containsEntry("dispatch_lease_until", null);
        if ("JUDGING".equals(stage)) {
            assertThat(jdbc.queryForObject("SELECT status FROM benchmark_evaluations WHERE run_case_id=?",
                    String.class, claim.caseId())).isEqualTo("INTERRUPTED");
        }
        assertThat(shutdown.hasActiveCases(owner)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, sibling))
                .isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("RUNNING");
    }

    @Test
    void removedRunsCloseTheirCasesAndParent() {
        var missingSource = launch(service());
        var missingCandidate = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var pending = dispatch.pending(workerId);
        var atPreparation = pending.stream().filter(item -> item.benchmarkRunId().equals(missingCandidate.id()))
                .findFirst().orElseThrow();
        var candidate = UUID.randomUUID();
        transaction.execute(status -> dispatch.claim(atPreparation, owner, candidateCreation(candidate))).orElseThrow();

        jdbc.update("DELETE FROM runs WHERE id IN (?,?)", source, candidate);
        var unlinked = dispatch.pending(workerId).stream()
                .filter(item -> item.benchmarkRunId().equals(missingSource.id())).findFirst().orElseThrow();
        transaction.executeWithoutResult(status -> dispatch.failMissingSource(unlinked, owner));
        var linked = dispatch.active(workerId).getFirst();
        transaction.executeWithoutResult(status -> dispatch.syncCandidate(linked, owner));

        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, missingSource.id()))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, missingCandidate.id()))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForMap("SELECT status,error_code FROM benchmark_run_cases WHERE benchmark_run_id=?",
                missingSource.id())).containsEntry("status", "FAILED").containsEntry("error_code", "SOURCE_PURGED");
        assertThat(jdbc.queryForMap("""
                SELECT status,error_code,candidate_run_uuid FROM benchmark_run_cases WHERE benchmark_run_id=?
                """, missingCandidate.id())).containsEntry("status", "FAILED")
                .containsEntry("error_code", "CANDIDATE_PURGED").containsEntry("candidate_run_uuid", candidate);
    }

    @Test
    void resolvedAssistanceClearsItsGateWithoutFinishingTheCase() {
        var benchmarkRun = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var candidate = UUID.randomUUID();
        var pending = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(status -> dispatch.claim(pending, owner, candidateCreation(candidate)))
                .orElseThrow();
        jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='ASSISTANCE_REQUIRED', candidate_status='WAITING_GATE', assistance_gate_id=?,
                    health_reason='Required input', finished_at=NULL
                WHERE id=?
                """, UUID.randomUUID(), claim.caseId());
        jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=?", candidate);
        var active = dispatch.active(workerId).getFirst();

        transaction.executeWithoutResult(status -> dispatch.syncCandidate(active, owner));

        assertThat(jdbc.queryForMap("""
                SELECT status,assistance_gate_id,health_reason,finished_at FROM benchmark_run_cases WHERE benchmark_run_id=?
                """, benchmarkRun.id())).containsEntry("status", "RUNNING").containsEntry("assistance_gate_id", null)
                .containsEntry("health_reason", null).containsEntry("finished_at", null);
    }

    @Test
    void onlyCurrentCaseOwnerOffersAssistanceForTheCurrentAutomaticGate() {
        var benchmarkRun = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        var candidate = UUID.randomUUID();
        var pending = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(status -> dispatch.claim(pending, owner, candidateCreation(candidate)))
                .orElseThrow();
        jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING' WHERE id=?", claim.caseId());
        jdbc.update("UPDATE runs SET status='WAITING_GATE' WHERE id=?", candidate);
        UUID attempt = UUID.randomUUID();
        UUID gate = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at)
                VALUES (?,?,'done','ai',1,'WAITING_GATE',now())
                """, attempt, candidate);
        jdbc.update("""
                INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                VALUES (?,?,?,'done','AI_CLARIFICATION','AWAITING_INPUT',now())
                """, gate, candidate, attempt);
        var gates = new BenchmarkGateOwnership(jdbc, new WorkerOwnerAdmissionService(currentRegistry()));
        assertThat(gates.pending("other")).isEmpty();
        var target = gates.pending(workerId).getFirst();
        assertThat(target.gateId()).isEqualTo(gate);
        assertThatThrownBy(() -> transaction.executeWithoutResult(ignored ->
                gates.requestAssistance(target, new Identity(workerId, UUID.randomUUID()))))
                .isInstanceOf(RunWorkerUnavailableException.class);
        jdbc.update("UPDATE benchmark_runs SET gate_mode='MANUAL' WHERE id=?", benchmarkRun.id());
        assertThat(gates.pending(workerId)).isEmpty();
        jdbc.update("UPDATE benchmark_runs SET gate_mode='AUTOMATIC' WHERE id=?", benchmarkRun.id());
        jdbc.update("UPDATE gate_instances SET resource_version=1 WHERE id=?", gate);
        transaction.executeWithoutResult(ignored -> gates.requestAssistance(target, owner));
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, claim.caseId()))
                .isEqualTo("RUNNING");

        transaction.executeWithoutResult(ignored -> gates.requestAssistance(gates.pending(workerId).getFirst(), owner));

        assertThat(jdbc.queryForMap("SELECT status,assistance_gate_id FROM benchmark_run_cases WHERE id=?", claim.caseId()))
                .containsEntry("status", "ASSISTANCE_REQUIRED").containsEntry("assistance_gate_id", gate);
        assertThat(gates.pending(workerId)).isEmpty();
    }

    @Test
    void cancelledPendingCaseNeverCreatesCandidate() {
        var parent = launch(service());
        UUID caseId = parent.cases().getFirst().id();
        var cancellation = mock(ExecutionCancelUseCase.class);
        new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager()).cancel(caseId, null);
        var preparation = mock(RunCreationPreparationService.class);
        var checkout = mock(OwnedBenchmarkCheckout.class);
        dispatcher(candidateDispatch(mock(OwnedRunWorkspaceTxService.class)), preparation, checkout).tick();
        assertThat(caseStatus(caseId)).isEqualTo("CANCELLED");
        assertThat(parentStatus(parent.id())).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT candidate_run_id FROM benchmark_run_cases WHERE id=?", UUID.class, caseId)).isNull();
        verifyNoInteractions(preparation, checkout, cancellation);
    }

    @Test
    void cancellationDuringCandidatePreparationPreventsAtomicCandidateAdmission() {
        var parent = launch(service());
        UUID caseId = parent.cases().getFirst().id();
        var cancellation = mock(ExecutionCancelUseCase.class);
        var stops = new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager());
        var preparation = mock(RunCreationPreparationService.class);
        var checkout = mock(OwnedBenchmarkCheckout.class);
        UUID candidate = UUID.randomUUID();
        when(preparation.prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class))).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            stops.cancel(caseId, null);
            return candidateCreation(candidate);
        });
        var state = mock(OwnedRunWorkspaceTxService.class);
        dispatcher(candidateDispatch(state), preparation, checkout).tick();
        assertThat(caseStatus(caseId)).isEqualTo("CANCELLED");
        assertThat(parentStatus(parent.id())).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE id=?", Integer.class, candidate)).isZero();
        assertThat(jdbc.queryForObject("SELECT candidate_run_uuid FROM benchmark_run_cases WHERE id=?", UUID.class, caseId)).isNull();
        verifyNoInteractions(checkout, cancellation, state);
    }

    @Test
    void cancellationAfterCheckoutCannotPublishCandidateWorkspace() throws Exception {
        var parent = launch(service());
        UUID caseId = parent.cases().getFirst().id();
        UUID candidate = UUID.randomUUID();
        var preparation = mock(RunCreationPreparationService.class);
        when(preparation.prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class))).thenReturn(candidateCreation(candidate));
        when(runs.findById(candidate)).thenReturn(Optional.of(RunEntity.builder().id(candidate).projectId(project)
                .status(RunStatus.CREATED).currentNodeId("done").build()));
        var cancellation = mock(ExecutionCancelUseCase.class);
        var stops = new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager());
        var checkout = mock(OwnedBenchmarkCheckout.class);
        when(checkout.prepare(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            stops.cancel(caseId, null);
            verify(cancellation).cancelRun(candidate, null);
            // Durable Stop was accepted by the execution domain while checkout was in progress.
            jdbc.update("UPDATE runs SET status='STOPPING',resource_version=resource_version+1 WHERE id=?", candidate);
            return Map.of("api", "a".repeat(40));
        });
        var state = mock(OwnedRunWorkspaceTxService.class);
        var workspacePreparation = mock(BenchmarkCandidateWorkspace.class);
        var wake = mock(OwnedRunDispatcher.class);
        var dispatcher = dispatcher(candidateDispatch(state), preparation, checkout, workspacePreparation, wake);
        dispatcher.tick();
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id=?", String.class, candidate)).isEqualTo("STOPPING");
        verifyNoInteractions(state, workspacePreparation, wake);
        // Observe the completed owner Stop through the real benchmark reconciliation transaction.
        jdbc.update("UPDATE runs SET status='CANCELLED',resource_version=resource_version+1 WHERE id=?", candidate);
        dispatcher.tick();
        assertThat(caseStatus(caseId)).isEqualTo("CANCELLED");
        assertThat(parentStatus(parent.id())).isEqualTo("CANCELLED");
    }

    @Test
    void ownedPendingSiblingCancellationsFinishTheirParentOnce() throws Exception {
        addSecondSource();
        var parent = launch(service());
        var cancellation = mock(ExecutionCancelUseCase.class);
        var stops = new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager());
        var start = new CountDownLatch(1);
        long version = parentVersion(parent.id());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = parent.cases().stream().map(item -> pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                stops.cancel(item.id(), null);
                return null;
            })).toList();
            start.countDown();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForList("SELECT status FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal",
                String.class, parent.id())).containsExactly("CANCELLED", "CANCELLED");
        assertThat(parentStatus(parent.id())).isEqualTo("CANCELLED");
        assertThat(parentVersion(parent.id())).isEqualTo(version + 1);
        verifyNoInteractions(cancellation);
    }

    @Test
    void cancellingLastPendingCaseFinishesParentWithMixedOutcomes() {
        var parent = launch(service());
        UUID caseId = parent.cases().getFirst().id();
        for (String status : List.of("EVALUATED", "FAILED")) {
            jdbc.update("""
                    INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                        feature_request,status,worker_id,availability_status) VALUES (?,?,?,?,'{}','sibling',?,?,'HEALTHY')
                    """, UUID.randomUUID(), parent.id(), "EVALUATED".equals(status) ? 2 : 3, UUID.randomUUID(), status, workerId);
        }
        var cancellation = mock(ExecutionCancelUseCase.class);
        new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager()).cancel(caseId, null);
        assertThat(caseStatus(caseId)).isEqualTo("CANCELLED");
        assertThat(parentStatus(parent.id())).isEqualTo("COMPLETED");
        verifyNoInteractions(cancellation);
    }

    @Test
    void ownedPendingCancellationRejectsACaseWithCandidateHistory() {
        var parent = launch(service());
        UUID caseId = parent.cases().getFirst().id();
        jdbc.update("UPDATE benchmark_run_cases SET candidate_run_uuid=? WHERE id=?", UUID.randomUUID(), caseId);
        var cancellation = mock(ExecutionCancelUseCase.class);
        var stops = new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager());
        assertThatThrownBy(() -> stops.cancel(caseId, null)).isInstanceOf(ConflictException.class);
        assertThat(caseStatus(caseId)).isEqualTo("PENDING");
        assertThat(parentStatus(parent.id())).isEqualTo("RUNNING");
        verifyNoInteractions(cancellation);
    }

    @Test
    void failingCandidateBacklinkPersistenceCannotLeaveAnOrphanRun() {
        var parent = launch(service());
        var owner = new Identity(workerId, incarnation);
        var failingJdbc = spy(jdbc);
        var dispatch = new OwnedBenchmarkDispatchRepository(failingJdbc, projectRepository(),
                new WorkerOwnerAdmissionService(currentRegistry()), mock(OwnedRunWorkspaceTxService.class));
        var item = dispatch.pending(workerId).getFirst();
        UUID abandoned = UUID.randomUUID();
        doThrow(new IllegalStateException("candidate backlink persistence failed"))
                .doCallRealMethod().when(failingJdbc).update(contains("SET status='PREPARING'"), any(Object[].class));
        assertThatThrownBy(() -> transaction.execute(ignored -> dispatch.claim(item, owner, candidateCreation(abandoned))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE id=?", Integer.class, abandoned)).isZero();
        assertThat(caseStatus(item.id())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT candidate_run_uuid FROM benchmark_run_cases WHERE id=?", UUID.class, item.id())).isNull();
        UUID replacement = UUID.randomUUID();
        var claim = transaction.execute(ignored -> dispatch.claim(item, owner, candidateCreation(replacement))).orElseThrow();
        assertThat(claim.candidateRunId()).isEqualTo(replacement);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE project_id=? AND launch_source='BENCHMARK'",
                Integer.class, project)).isOne();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "candidate-model")
    void ownerDispatchUsesFrozenCandidateModelAndQueuesOneCandidate(String model) throws Exception {
        availableModels.add(new AcpModelInfo("candidate-model", "Candidate model", ""));
        var service = service();
        var request = draft(model, Map.of());
        var prepared = service.prepareOwnedCases(basketId, 0, request, null);
        var parent = transaction.execute(ignored -> {
            service.lockActiveLaunchProject(project);
            service.lockPreparedOwners(prepared);
            return service.launchWithLockedProject(benchmark, 0, request, "actor", prepared);
        });
        var config = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree(jdbc.queryForObject(
                "SELECT config_json FROM benchmark_runs WHERE id=?", String.class, parent.id()));
        if (model == null) {
            config.remove("run_model");
            jdbc.update("UPDATE benchmark_runs SET config_json=?, catalog_snapshot_json=NULL WHERE id=?", config.toString(), parent.id());
        } else {
            assertThat(config.path("run_model").asText()).isEqualTo(model);
        }
        UUID candidate = UUID.randomUUID();
        var owner = new Identity(workerId, incarnation);
        var preparation = mock(RunCreationPreparationService.class);
        when(preparation.prepareBenchmarkRun(any(), eq(owner), any(CatalogExecutionSnapshots.Snapshot.class)))
                .thenReturn(candidateCreation(candidate, "challenger@1"));
        when(runs.findById(candidate)).thenReturn(Optional.of(RunEntity.builder().id(candidate).projectId(project)
                .status(RunStatus.CREATED).currentNodeId("done").build()));
        var checkout = mock(OwnedBenchmarkCheckout.class);
        var baseShas = Map.of("api", "a".repeat(40));
        when(checkout.prepare(eq(owner), any(), any(), any(), eq(List.of("api")), any())).thenReturn(baseShas);
        var workspacePreparation = mock(BenchmarkCandidateWorkspace.class);
        var manifest = new RunWorkspaceManifest(1, new RunCheckoutPlan(1, candidate, workerId, baseShas), List.of(), Map.of());
        var work = new RunWork(candidate, workerId, incarnation, 0, "done", null);
        when(workspacePreparation.complete(work, baseShas)).thenReturn(manifest);
        var state = mock(OwnedRunWorkspaceTxService.class);
        when(state.publishBenchmarkWorkspaceReady(work, manifest)).thenAnswer(call ->
                jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=? AND status='CREATED'", candidate) == 1);
        var wake = mock(OwnedRunDispatcher.class);
        var dispatcher = dispatcher(candidateDispatch(state), preparation, checkout, workspacePreparation, wake);
        dispatcher.tick();
        dispatcher.tick();
        var command = org.mockito.ArgumentCaptor.forClass(ru.hgd.sdlc.application.execution.command.CreateRunCommand.class);
        var capturedSnapshot = org.mockito.ArgumentCaptor.forClass(CatalogExecutionSnapshots.Snapshot.class);
        verify(preparation).prepareBenchmarkRun(command.capture(), eq(owner), capturedSnapshot.capture());
        assertThat(capturedSnapshot.getValue().benchmarkFlow().getCanonicalName()).isEqualTo("challenger@1");
        assertThat(jdbc.queryForObject("SELECT catalog_snapshot_json FROM benchmark_runs WHERE id=?", String.class, parent.id())).isNotBlank();
        assertThat(command.getValue().runModel()).isEqualTo(model);
        assertThat(command.getValue().flowCanonicalName()).isEqualTo("challenger@1");
        assertThat(caseStatus(parent.cases().getFirst().id())).isEqualTo("RUNNING");
        verify(wake).wake(owner, candidate);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = GateKind.class, names = {"HUMAN_INPUT", "AI_CLARIFICATION"})
    void automaticAssistanceFollowsCurrentGateThenReturnsToRunningAndEvidence(GateKind kind) {
        var parent = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        UUID candidate = UUID.randomUUID();
        var pending = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> dispatch.claim(pending, owner, candidateCreation(candidate))).orElseThrow();
        jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING',candidate_status='WAITING_GATE' WHERE id=?", claim.caseId());
        jdbc.update("UPDATE runs SET status='WAITING_GATE' WHERE id=?", candidate);
        var gateOwnership = new BenchmarkGateOwnership(jdbc, new WorkerOwnerAdmissionService(currentRegistry()));
        var policy = new BenchGatePolicyService(jdbc);
        var run = new BenchmarkGatePolicy.Candidate(candidate, true);
        var human = User.builder().id(UUID.randomUUID()).username("operator").enabled(true).build();
        UUID first = openInputGate(candidate, kind, 1);
        assertThat(policy.isClarificationAllowed(run, first, human)).isFalse();
        var target = gateOwnership.pending(workerId).getFirst();
        assertThat(target.gateId()).isEqualTo(first);
        transaction.executeWithoutResult(ignored -> gateOwnership.requestAssistance(target, owner));
        assertThat(caseStatus(claim.caseId())).isEqualTo("ASSISTANCE_REQUIRED");
        assertThat(parentStatus(parent.id())).isEqualTo("RUNNING");
        assertThat(policy.isClarificationAllowed(run, first, human)).isTrue();
        assertThat(policy.isClarificationAllowed(run, first, BenchGatePolicyService.benchmarkSystemUser())).isFalse();
        assertThat(gateOwnership.pending(workerId)).isEmpty();

        closeInputGate(first);
        UUID second = openInputGate(candidate, kind, 2);
        assertThat(policy.isClarificationAllowed(run, second, human)).isFalse();
        transaction.executeWithoutResult(ignored -> gateOwnership.requestAssistance(gateOwnership.pending(workerId).getFirst(), owner));
        assertThat(policy.isClarificationAllowed(run, first, human)).isFalse();
        assertThat(policy.isClarificationAllowed(run, second, human)).isTrue();
        closeInputGate(second);
        jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=?", candidate);
        transaction.executeWithoutResult(ignored -> dispatch.syncCandidate(dispatch.active(workerId).getFirst(), owner));
        assertThat(caseStatus(claim.caseId())).isEqualTo("RUNNING");
        assertThat(policy.isClarificationAllowed(run, second, human)).isFalse();
        jdbc.update("UPDATE runs SET status='COMPLETED' WHERE id=?", candidate);
        transaction.executeWithoutResult(ignored -> dispatch.syncCandidate(dispatch.active(workerId).getFirst(), owner));
        assertThat(caseStatus(claim.caseId())).isEqualTo("EVIDENCE_PENDING");
    }

    @Test
    void manualClarificationAllowsHumanAndStopsAssistanceAfterCancellation() {
        var parent = launch(service());
        var owner = new Identity(workerId, incarnation);
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        UUID candidate = UUID.randomUUID();
        var pending = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> dispatch.claim(pending, owner, candidateCreation(candidate))).orElseThrow();
        jdbc.update("UPDATE benchmark_runs SET gate_mode='MANUAL' WHERE id=?", parent.id());
        jdbc.update("UPDATE benchmark_run_cases SET status='RUNNING',candidate_status='WAITING_GATE' WHERE id=?", claim.caseId());
        jdbc.update("UPDATE runs SET status='WAITING_GATE' WHERE id=?", candidate);
        UUID gate = openInputGate(candidate, GateKind.AI_CLARIFICATION, 1);
        var run = new BenchmarkGatePolicy.Candidate(candidate, true);
        var policy = new BenchGatePolicyService(jdbc);
        var human = User.builder().id(UUID.randomUUID()).username("operator").enabled(true).build();
        var gateOwnership = new BenchmarkGateOwnership(jdbc, new WorkerOwnerAdmissionService(currentRegistry()));
        assertThat(policy.isClarificationAllowed(run, gate, human)).isTrue();
        assertThat(policy.isClarificationAllowed(run, gate, BenchGatePolicyService.benchmarkSystemUser())).isFalse();
        assertThat(gateOwnership.pending(workerId)).isEmpty();
        var approvals = mock(OwnedBenchmarkGateApproval.class);
        // Manual cases are not handed to automatic approval or assistance by the current owner scan.
        new OwnedBenchmarkGateDispatch(worker, gateOwnership, approvals).tick();
        verifyNoInteractions(approvals);
        assertThat(caseStatus(claim.caseId())).isEqualTo("RUNNING");

        var cancellation = mock(ExecutionCancelUseCase.class);
        new OwnedBenchmarkCaseStop(jdbc, cancellation, transaction.getTransactionManager()).cancel(claim.caseId(), human);
        verify(cancellation).cancelRun(candidate, human);
        jdbc.update("UPDATE runs SET status='CANCELLED' WHERE id=?", candidate);
        transaction.executeWithoutResult(ignored -> dispatch.syncCandidate(dispatch.active(workerId).getFirst(), owner));
        assertThat(caseStatus(claim.caseId())).isEqualTo("CANCELLED");
        assertThat(policy.isClarificationAllowed(run, gate, human)).isFalse();
    }

    private UUID openInputGate(UUID candidate, GateKind kind, int attemptNo) {
        UUID attempt = UUID.randomUUID(), gate = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line)
                VALUES (?,?,'done',?,?,'WAITING_GATE',now(),true)
                """, attempt, candidate, kind == GateKind.AI_CLARIFICATION ? "ai" : "human_input", attemptNo);
        jdbc.update("""
                INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                VALUES (?,?,?,'done',?,'AWAITING_INPUT',now())
                """, gate, candidate, attempt, kind.name());
        return gate;
    }

    private void closeInputGate(UUID gate) {
        jdbc.update("UPDATE gate_instances SET status='SUBMITTED',closed_at=now() WHERE id=?", gate);
        jdbc.update("UPDATE node_executions SET status='SUCCEEDED',finished_at=now() WHERE id=(SELECT node_execution_id FROM gate_instances WHERE id=?)", gate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EVALUATED", "EVALUATION_FAILED"})
    void rerunsEvaluationButNeverStartsAnOverlappingAttempt(String status) {
        var item = prepareRetryCase(status, true);
        retry(item);
        assertThat(caseStatus(item.caseId())).isEqualTo("JUDGING");
        assertThat(jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases WHERE id=?", String.class, item.caseId())).isEqualTo("PENDING");
        assertThat(parentStatus(item.parentId())).isEqualTo("RUNNING");
        assertThatThrownBy(() -> retry(item)).isInstanceOf(ConflictException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void evidenceFailureAlwaysRetriesPreparationEvenWithoutAnEvidenceRecord(boolean hasEvidence) {
        var item = prepareRetryCase("EVIDENCE_FAILED", hasEvidence);
        retry(item);
        assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_PENDING");
        var row = jdbc.queryForMap("""
                SELECT judge_status,dispatch_token,dispatch_lease_until,error_code,error_message,health_reason,health_checked_at
                FROM benchmark_run_cases WHERE id=?
                """, item.caseId());
        assertThat(row).containsEntry("judge_status", "NOT_RUN").containsEntry("dispatch_token", null)
                .containsEntry("dispatch_lease_until", null).containsEntry("error_code", null).containsEntry("error_message", null)
                .containsEntry("health_reason", null).containsEntry("health_checked_at", null);
        assertThat(parentStatus(item.parentId())).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT finished_at FROM benchmark_runs WHERE id=?", java.sql.Timestamp.class, item.parentId())).isNull();
        assertThatThrownBy(() -> retry(item)).isInstanceOf(ConflictException.class);
    }

    @Test
    void concurrentRetryRequestsQueueOnlyOnce() throws Exception {
        var item = prepareRetryCase("EVIDENCE_FAILED", false);
        long before = parentVersion(item.parentId());
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = java.util.stream.IntStream.range(0, 2).mapToObj(index -> pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                try { retry(item); return true; } catch (ConflictException expected) { return false; }
            })).toList();
            start.countDown();
            int accepted = 0;
            for (var task : tasks) if (task.get(10, TimeUnit.SECONDS)) accepted++;
            assertThat(accepted).isOne();
        }
        assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_PENDING");
        assertThat(parentVersion(item.parentId())).isEqualTo(before + 1);
    }

    @Test
    void retryLocksParentBeforeChangingTheCaseAndRejectsStaleParentCompletion() throws Exception {
        var item = prepareRetryCase("EVIDENCE_FAILED", false);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var blocked = transaction.execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, item.parentId());
                var started = new CountDownLatch(1);
                var result = pool.submit(() -> { started.countDown(); retry(item); return null; });
                try {
                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                    result.get(250, TimeUnit.MILLISECONDS);
                    throw new AssertionError("Retry changed the case while another parent transaction held its lock");
                } catch (TimeoutException expected) {
                    assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_FAILED");
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
                return result;
            });
            blocked.get(10, TimeUnit.SECONDS);
        }
        transaction.executeWithoutResult(ignored -> BenchmarkRunCompletion.finishParentIfTerminal(jdbc, item.parentId()));
        assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_PENDING");
        assertThat(parentStatus(item.parentId())).isEqualTo("RUNNING");
    }

    @Test
    void failureReopeningParentRollsBackTheCaseRetry() {
        var item = prepareRetryCase("EVIDENCE_FAILED", false);
        var failing = spy(jdbc);
        doThrow(new IllegalStateException("parent update failed")).when(failing)
                .update(contains("UPDATE benchmark_runs SET status='RUNNING'"), any(Object[].class));
        var retry = retryService(failing);
        assertThatThrownBy(() -> transaction.executeWithoutResult(ignored -> retry.retry(item.caseId())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_FAILED");
        assertThat(parentStatus(item.parentId())).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases WHERE id=?", String.class, item.caseId())).isEqualTo("old error");
    }

    @ParameterizedTest
    @ValueSource(strings = {"source_run_id", "candidate_run_id"})
    void explicitlyPurgedRunCannotBeRetried(String column) {
        var item = prepareRetryCase("EVIDENCE_FAILED", false);
        jdbc.update("UPDATE benchmark_run_cases SET " + column + "=NULL WHERE id=?", item.caseId());
        assertThatThrownBy(() -> retry(item)).isInstanceOf(ConflictException.class);
        assertThat(caseStatus(item.caseId())).isEqualTo("EVIDENCE_FAILED");
    }

    @Test
    void failedEvaluationStillRequiresEvidence() {
        var item = prepareRetryCase("EVALUATION_FAILED", false);
        assertThatThrownBy(() -> retry(item)).isInstanceOf(ConflictException.class);
        assertThat(caseStatus(item.caseId())).isEqualTo("EVALUATION_FAILED");
    }

    private record RetryFixture(UUID parentId, UUID caseId) {}

    private RetryFixture prepareRetryCase(String status, boolean evidence) {
        var parent = launch(service());
        var dispatch = candidateDispatch(mock(OwnedRunWorkspaceTxService.class));
        UUID candidate = UUID.randomUUID();
        var owner = new Identity(workerId, incarnation);
        var pending = dispatch.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> dispatch.claim(pending, owner, candidateCreation(candidate))).orElseThrow();
        jdbc.update("UPDATE runs SET status='COMPLETED' WHERE id=?", candidate);
        jdbc.update("""
                UPDATE benchmark_run_cases SET status=?, candidate_status='COMPLETED',judge_status='VALID',
                    dispatch_token=?,dispatch_lease_until=clock_timestamp(),error_code='OLD',error_message='old error',
                    health_reason='old health error',health_checked_at=clock_timestamp()
                WHERE id=?
                """, status, UUID.randomUUID(), claim.caseId());
        jdbc.update("UPDATE benchmark_runs SET status='COMPLETED',finished_at=clock_timestamp() WHERE id=?", parent.id());
        if (evidence) {
            jdbc.update("""
                    INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at)
                    VALUES (?,?,?,'{}',repeat('a',64),clock_timestamp())
                    """, UUID.randomUUID(), claim.caseId(), workspace.resolve("benchmark-evidence").resolve(parent.id().toString()).resolve("case-1").toString());
        }
        return new RetryFixture(parent.id(), claim.caseId());
    }

    private BenchmarkJudgeRetry retryService(JdbcTemplate connection) {
        return new BenchmarkJudgeRetry(connection, ownership());
    }

    private void retry(RetryFixture item) {
        transaction.executeWithoutResult(ignored -> retryService(jdbc).retry(item.caseId()));
    }

    @Test
    void repeatedLaunchesKeepSeparateCasesAndTheSameConfigurationFingerprint() throws Exception {
        var runService = service(false);
        var definitions = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), baskets, runService);
        definitions.configureLaunchTransaction(transaction.getTransactionManager());
        var initial = draft(null, Map.of());
        var saved = transaction.execute(ignored -> definitions.update(benchmark, initial, 0));
        var first = definitions.launch(benchmark, saved.resourceVersion(), 0, "actor");
        var second = definitions.launch(benchmark, saved.resourceVersion(), 0, "actor");
        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(first.benchmarkId()).isEqualTo(benchmark);
        assertThat(second.benchmarkId()).isEqualTo(benchmark);
        assertThat(first.status()).isEqualTo("RUNNING");
        assertThat(second.status()).isEqualTo("RUNNING");
        assertThat(first.cases()).hasSize(1);
        assertThat(second.cases()).hasSize(1);
        assertThat(first.cases().getFirst().id()).isNotEqualTo(second.cases().getFirst().id());
        assertThat(first.configHash()).isEqualTo(second.configHash());
        assertThat(first.runModel()).isNull();
        var modelA = draft(" candidate-a ", Map.of());
        var modelB = draft("candidate-b", Map.of());
        runService.validateDraft(modelA);
        var a = transaction.execute(ignored -> definitions.update(benchmark, modelA, saved.resourceVersion()));
        var runA = definitions.launch(benchmark, a.resourceVersion(), 0, "actor");
        var b = transaction.execute(ignored -> definitions.update(benchmark, modelB, a.resourceVersion()));
        var runB = definitions.launch(benchmark, b.resourceVersion(), 0, "actor");
        assertThat(runService.get(runA.id()).runModel()).isEqualTo("candidate-a");
        assertThat(runService.get(runB.id()).runModel()).isEqualTo("candidate-b");
        assertThat(runA.configHash()).isNotEqualTo(runB.configHash()).isNotEqualTo(first.configHash());
        assertThat(first.configHash()).isNotEqualTo(runA.configHash());
        assertThat(new ObjectMapper().readTree(jdbc.queryForObject("SELECT config_json FROM benchmark_runs WHERE id=?",
                String.class, runA.id())).path("run_model").asText()).isEqualTo("candidate-a");
        assertThat(jdbc.queryForObject("SELECT model FROM benchmark_judge_configs WHERE benchmark_run_id=?", String.class, runA.id()))
                .isEqualTo("model");
        availableModels.removeIf(model -> !"model".equals(model.modelId()));
        assertThatThrownBy(() -> runService.validateDraft(modelA)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> definitions.launch(benchmark, b.resourceVersion(), 0, "actor"))
                .isInstanceOf(ValidationException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_runs WHERE benchmark_id=?", Integer.class, benchmark)).isEqualTo(4);
        referenceFlow.setStatus(FlowStatus.DRAFT);
        assertThatThrownBy(() -> runService.validateDraft(initial)).isInstanceOf(ValidationException.class);
    }

    @Test
    void savingConfigurationDoesNotLaunchAndRepeatedLaunchesUseTheSameDefinition() {
        jdbc.update("DELETE FROM benchmarks WHERE id=?", benchmark);
        var runService = service(false);
        var definitions = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), baskets, runService);
        definitions.configureLaunchTransaction(transaction.getTransactionManager());
        var saved = transaction.execute(ignored -> definitions.create(draft("candidate-a", Map.of("TOKEN", "secret")), "operator"));
        assertThat(saved.resourceVersion()).isZero();
        assertThat(saved.config().runModel()).isEqualTo("candidate-a");
        assertThat(saved.config().env()).isEmpty();
        assertThat(saved.envKeys()).containsExactly("TOKEN");
        assertThat(saved.runs()).isEmpty();
        var edited = transaction.execute(ignored -> definitions.update(saved.id(), draft("candidate-b", Map.of()), saved.resourceVersion()));
        assertThat(edited.resourceVersion()).isEqualTo(1);
        assertThat(edited.config().runModel()).isEqualTo("candidate-b");
        assertThatThrownBy(() -> transaction.execute(ignored -> definitions.update(saved.id(), draft("candidate-b", Map.of()), 0)))
                .isInstanceOf(ConflictException.class);
        var first = definitions.launch(saved.id(), edited.resourceVersion(), 0, "operator");
        var second = definitions.launch(saved.id(), edited.resourceVersion(), 0, "operator");
        assertThat(first.benchmarkId()).isEqualTo(saved.id());
        assertThat(second.benchmarkId()).isEqualTo(saved.id());
        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(first.runModel()).isEqualTo("candidate-b");
        assertThat(second.runModel()).isEqualTo("candidate-b");
        assertThat(first.envKeys()).containsExactly("TOKEN");
        assertThat(second.configHash()).isEqualTo(first.configHash());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_runs WHERE benchmark_id=?", Integer.class, saved.id())).isEqualTo(2);
    }

    @Test
    void editingCopiesCasesWithoutChangingTheSavedBenchmarkBasket() {
        var baskets = new BenchmarkBasketService(jdbc, new BenchmarkSourceRunsService(runs, null), new ObjectMapper(), ownership());
        var copy = transaction.execute(ignored -> baskets.copy(basketId, "actor"));
        assertThat(copy.id()).isNotEqualTo(basketId);
        assertThat(copy.cases().getFirst().sourceRunId()).isEqualTo(source);
        assertThatThrownBy(() -> transaction.execute(ignored -> baskets.removeCase(basketId, basketCase)))
                .isInstanceOf(ConflictException.class);
        assertThat(baskets.get(basketId).cases()).hasSize(1);
        assertThat(transaction.execute(ignored -> baskets.removeCase(copy.id(), copy.cases().getFirst().id())).cases()).isEmpty();
    }

    @Test
    void registryAggregatesCasesAndRunsIndependentlyAndRespectsProjectScope() throws Exception {
        var runService = service();
        addSecondSource();
        var completed = launch(runService);
        var running = launch(runService);
        jdbc.update("UPDATE benchmark_runs SET status='COMPLETED',created_at=clock_timestamp()-interval '1 day' WHERE id=?", completed.id());
        jdbc.update("UPDATE benchmark_run_cases SET status='EVALUATED',health_checked_at=clock_timestamp() WHERE benchmark_run_id=?", completed.id());
        jdbc.update("DELETE FROM benchmark_run_cases WHERE id=?", completed.cases().getLast().id());
        jdbc.update("UPDATE benchmark_run_cases SET status='ASSISTANCE_REQUIRED',health_checked_at=clock_timestamp() WHERE benchmark_run_id=?", running.id());
        jdbc.update("UPDATE benchmarks SET config_json=? WHERE id=?", new ObjectMapper().writeValueAsString(draft(null, Map.of())), benchmark);
        UUID empty = insertEmptyDefinition(project);
        var definitions = new BenchmarkDefinitionService(jdbc, new ObjectMapper(), baskets, runService);
        var rows = definitions.registry(List.of(project));
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().filter(row -> row.id().equals(benchmark)).findFirst().orElseThrow()).satisfies(row -> {
            assertThat(row.referenceFlow()).isEqualTo("reference@1");
            assertThat(row.challengerFlow()).isEqualTo("challenger@1");
            assertThat(row.gateMode()).isEqualTo("AUTOMATIC");
            // addSecondSource replaces the persisted basket as well as the live source inspection fixture.
            assertThat(row.basketCaseCount()).isEqualTo(2);
            assertThat(row.runCount()).isEqualTo(2);
            assertThat(row.completedRunCount()).isEqualTo(1);
            assertThat(row.runCaseCount()).isEqualTo(3);
            assertThat(row.assistanceRequiredRunCount()).isEqualTo(1);
            assertThat(row.lastRunStatus()).isEqualTo("RUNNING");
            assertThat(row.hasRunningRun()).isTrue();
            assertThat(row.latestHealthCheck()).isNotNull();
        });
        assertThat(rows.stream().filter(row -> row.id().equals(empty)).findFirst().orElseThrow()).satisfies(row -> {
            assertThat(row.runCount()).isZero();
            assertThat(row.runCaseCount()).isZero();
            assertThat(row.lastRunStatus()).isNull();
            assertThat(row.latestHealthCheck()).isNull();
            assertThat(row.hasRunningRun()).isFalse();
        });
        assertThat(definitions.registry(List.of())).isEmpty();
        var scope = new java.util.ArrayList<UUID>();
        scope.add(project);
        var projectRow = jdbc.queryForMap("SELECT team_id,scm_provider_id FROM projects WHERE id=?", project);
        for (int i = 1; i < 50; i++) {
            UUID next = UUID.randomUUID();
            jdbc.update("INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at) VALUES (?,?,'ACTIVE',?,?,now(),now())",
                    next, "registry scope " + next, projectRow.get("team_id"), projectRow.get("scm_provider_id"));
            scope.add(next);
            insertEmptyDefinition(next);
        }
        var countedJdbc = spy(jdbc);
        var counted = new BenchmarkDefinitionService(countedJdbc, new ObjectMapper(), baskets, runService);
        for (int projects : List.of(1, 10, 50)) {
            org.mockito.Mockito.clearInvocations(countedJdbc);
            assertThat(counted.registry(scope.subList(0, projects))).hasSize(projects + 1);
            verify(countedJdbc).query(any(org.springframework.jdbc.core.PreparedStatementCreator.class),
                    org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<BenchmarkDefinitionService.RegistryRow>>any());
        }
    }

    private UUID insertEmptyDefinition(UUID projectId) {
        UUID basket = UUID.randomUUID(), definition = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at)
                VALUES (?,?,'reference@2','[]','actor',now(),now())
                """, basket, projectId);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','actor',now(),now())
                """, definition, projectId, basket);
        return definition;
    }

    private BenchmarkRunService.DraftRequest draft(String model, Map<String, String> env) {
        return new BenchmarkRunService.DraftRequest(basketId, "challenger@1", "AUTOMATIC", "Judge", "model", "en",
                "", List.of(), List.of(), null, env, Map.of(), model);
    }

    private String caseStatus(UUID caseId) {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, caseId);
    }

    private String parentStatus(UUID runId) {
        return jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, runId);
    }

    private long parentVersion(UUID runId) {
        return jdbc.queryForObject("SELECT resource_version FROM benchmark_runs WHERE id=?", Long.class, runId);
    }

    private OwnedBenchmarkDispatchRepository candidateDispatch(OwnedRunWorkspaceTxService state) {
        return new OwnedBenchmarkDispatchRepository(jdbc, projectRepository(),
                new WorkerOwnerAdmissionService(currentRegistry()), state);
    }

    private ProjectRepository projectRepository() {
        var projects = mock(ProjectRepository.class);
        when(projects.lockById(project)).thenAnswer(call -> projectRow(" FOR UPDATE"));
        when(projects.findById(project)).thenAnswer(call -> projectRow(""));
        return projects;
    }

    private Optional<Project> projectRow(String lock) {
        return jdbc.query("SELECT status FROM projects WHERE id=?" + lock, (row, index) ->
                Project.builder().id(project).status(ProjectStatus.valueOf(row.getString(1))).build(), project)
                .stream().findFirst();
    }

    private void setProjectStatus(ProjectStatus status) {
        jdbc.update("UPDATE projects SET status=? WHERE id=?", status.name(), project);
    }

    private void useRealPreparation(RunCreationPreparationService preparation) {
        var startupAdmission = new RuntimeStartupAdmission();
        startupAdmission.applicationReady();
        ReflectionTestUtils.setField(preparation, "startupAdmission", startupAdmission);
        ReflectionTestUtils.setField(preparation, "createRunValidator", new CreateRunValidator());
        ReflectionTestUtils.setField(preparation, "projectRepository", projectRepository());
        when(preparation.prepareBenchmarkRun(any(), any(), any(CatalogExecutionSnapshots.Snapshot.class))).thenCallRealMethod();
    }

    private OwnedBenchmarkDispatcher dispatcher(OwnedBenchmarkDispatchRepository dispatch,
            RunCreationPreparationService preparation, OwnedBenchmarkCheckout checkout) {
        return dispatcher(dispatch, preparation, checkout, mock(BenchmarkCandidateWorkspace.class), mock(OwnedRunDispatcher.class));
    }

    private OwnedBenchmarkDispatcher dispatcher(OwnedBenchmarkDispatchRepository dispatch,
            RunCreationPreparationService preparation, OwnedBenchmarkCheckout checkout,
            BenchmarkCandidateWorkspace workspace, OwnedRunDispatcher ownerDispatcher) {
        var settings = mock(SettingsService.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(transaction.getTransactionManager());
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(dispatch);
        proxy.addAdvice(transactions);
        return new OwnedBenchmarkDispatcher(worker, ownerDispatcher, new RunActivityRegistry(),
                (OwnedBenchmarkDispatchRepository) proxy.getProxy(), new BenchmarkWorkDispatcher(Runnable::run, settings),
                new BenchmarkSourceRunsService(runs, mock(RunRepositoryRepository.class)), preparation, checkout, workspace,
                new ObjectMapper().findAndRegisterModules(), catalogSnapshots);
    }

    private PreparedRunCreation candidateCreation(UUID candidate) {
        return candidateCreation(candidate, "reference@1");
    }

    private PreparedRunCreation candidateCreation(UUID candidate, String canonicalFlow) {
        return new PreparedRunCreation(candidate, ignored -> {
            jdbc.update("""
                    INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                        current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                    VALUES (?,?,'main',?,'{}','CREATED','done','test','actor',now(),?,
                        'REQUIRE_ALL_GATES','BENCHMARK',?)
                    """, candidate, project, canonicalFlow, "bench-" + candidate, workerId);
            return RunEntity.builder().id(candidate).build();
        }, () -> run -> {});
    }

    private void expire(OwnedBenchmarkDispatchRepository.Claim claim) {
        jdbc.update("UPDATE benchmark_run_cases SET dispatch_lease_until=clock_timestamp() WHERE id=?", claim.caseId());
    }

    @Test
    void judgeRejectsStaleLeaseAndIncarnationAndCompletesOnlyAfterBothCasesFinish() {
        var created = launch(service());
        UUID caseId = created.cases().getFirst().id();
        var owner = new Identity(workerId, incarnation);
        var other = new Identity("judge-sibling-" + incarnation, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key) VALUES (?,?,'http://other.invalid','READY',now(),4,
                    '/another/workspace','local')
                """, other.workerId(), other.incarnationId());
        UUID secondCase = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,judge_status,availability_status,worker_id)
                VALUES (?,?,2,?,'{}','sibling','JUDGING','PENDING','HEALTHY',?)
                """, secondCase, created.id(), UUID.randomUUID(), other.workerId());
        jdbc.update("""
                UPDATE benchmark_run_cases SET status='JUDGING',judge_status='PENDING',
                    candidate_run_id=source_run_id,candidate_run_uuid=source_run_uuid WHERE id=?
                """, caseId);
        var judge = new OwnedBenchmarkJudgeRepository(jdbc,
                new WorkerOwnerAdmissionService(currentRegistry()));
        var pending = new OwnedBenchmarkJudgeRepository.Pending(caseId, created.id());
        assertThat(judge.pending(owner.workerId())).containsExactly(pending);
        assertThat(transaction.execute(ignored -> judge.claim(pending, other)).isEmpty()).isTrue();

        var initial = transaction.execute(ignored -> judge.claim(pending, owner)).orElseThrow();
        var firstAttempt = transaction.execute(ignored -> judge.startAttempt(initial));
        assertThat(transaction.execute(ignored -> judge.claim(pending, owner)).isEmpty()).isTrue();
        jdbc.update("UPDATE benchmark_run_cases SET dispatch_lease_until=clock_timestamp() WHERE id=?", caseId);
        assertThatThrownBy(() -> transaction.executeWithoutResult(ignored -> judge.finish(initial, firstAttempt,
                new BenchmarkJudgeResult("{}", null, "{}", null))))
                .isInstanceOf(RunWorkerUnavailableException.class);

        var replacement = new Identity(workerId, UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", replacement.incarnationId(), workerId);
        assertThat(transaction.execute(ignored -> judge.claim(pending, owner)).isEmpty()).isTrue();
        var resumed = transaction.execute(ignored -> judge.claim(pending, replacement)).orElseThrow();
        var next = transaction.execute(ignored -> judge.startAttempt(resumed));
        assertThat(next.number()).isEqualTo(2);
        transaction.executeWithoutResult(ignored -> judge.finish(resumed, next,
                new BenchmarkJudgeResult("{}", null, "{}", null)));
        assertThat(jdbc.queryForList("""
                SELECT status FROM benchmark_evaluations WHERE run_case_id=? ORDER BY attempt_no
                """, String.class, caseId)).containsExactly("INTERRUPTED", "VALID");
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("RUNNING");

        var sibling = judge.pending(other.workerId()).getFirst();
        var claim = transaction.execute(ignored -> judge.claim(sibling, other)).orElseThrow();
        transaction.executeWithoutResult(ignored -> judge.evidenceFailed(claim, null, "Unavailable"));
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("COMPLETED");
    }

    @Test
    void purgeDuringJudgeAttemptPreservesUnavailabilityAndDiscardsItsVerdict() {
        var created = launch(service());
        UUID caseId = created.cases().getFirst().id();
        var owner = new Identity(workerId, incarnation);
        jdbc.update("""
                UPDATE benchmark_run_cases SET status='JUDGING',judge_status='PENDING',
                    candidate_run_id=source_run_id,candidate_run_uuid=source_run_uuid WHERE id=?
                """, caseId);
        var judge = new OwnedBenchmarkJudgeRepository(jdbc,
                new WorkerOwnerAdmissionService(currentRegistry()));
        var pending = new OwnedBenchmarkJudgeRepository.Pending(caseId, created.id());
        var claim = transaction.execute(ignored -> judge.claim(pending, owner)).orElseThrow();
        var attempt = transaction.execute(ignored -> judge.startAttempt(claim));
        transaction.executeWithoutResult(ignored -> {
            jdbc.update("""
                    UPDATE benchmark_run_cases SET availability_status='UNAVAILABLE',
                        health_reason='Source or candidate Run explicitly purged' WHERE id=?
                    """, caseId);
            jdbc.update("DELETE FROM runs WHERE id=?", source);
        });

        transaction.executeWithoutResult(ignored -> judge.finish(claim, attempt,
                new BenchmarkJudgeResult("{}", null, "{}", null)));

        assertThat(jdbc.queryForMap("""
                SELECT status, availability_status, health_reason FROM benchmark_run_cases WHERE id=?
                """, caseId)).containsEntry("status", "EVIDENCE_FAILED")
                .containsEntry("availability_status", "UNAVAILABLE")
                .containsEntry("health_reason", "Source or candidate Run explicitly purged");
        assertThat(jdbc.queryForMap("""
                SELECT status, challenger_result_json FROM benchmark_evaluations WHERE id=?
                """, attempt.id())).containsEntry("status", "INTERRUPTED")
                .containsEntry("challenger_result_json", null);
        assertThat(jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, created.id()))
                .isEqualTo("COMPLETED");
    }

    private void mockHealthySource(UUID runId, Identity identity) {
        when(baskets.checkSource(any(Source.class), eq(List.of("api")), eq(identity), isNull()))
                .thenAnswer(call -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    assertThat(call.<Source>getArgument(0).id()).isEqualTo(runId);
                    return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of());
                });
    }

    private BenchmarkRunService.RunView launch(BenchmarkRunService service) {
        return commitLaunch(service, service.prepareOwnedCases(basketId, 0, config(), null));
    }

    private BenchmarkRunService.RunView commitLaunch(BenchmarkRunService service,
            BenchmarkRunService.PreparedCases prepared) {
        return transaction.execute(status -> {
            service.lockActiveLaunchProject(project);
            service.lockPreparedOwners(prepared);
            return service.launchWithLockedProject(benchmark, 0, config(), "actor", prepared);
        });
    }

    private void assertNoLaunch() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_runs WHERE benchmark_id=?",
                Integer.class, benchmark)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM benchmark_run_cases WHERE source_run_uuid=?
                """, Integer.class, source)).isZero();
    }

    private RunEntity sourceRun() {
        return RunEntity.builder().id(source).projectId(project).targetBranch("main").status(RunStatus.COMPLETED).flowSnapshotJson("{}")
                .workspaceRoot(workspace.resolve("runs").resolve(source.toString()).toString()).build();
    }

    private RunWorkspacePaths paths() {
        return new RunWorkspacePaths(null, null);
    }

    private WorkerRegistryRepositoryImpl currentRegistry() {
        return new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc), mock(WorkerSettingQueries.class),
                new MockEnvironment().withProperty("hgsdlc.scheduler.legacy-timers", "false"));
    }

    private BenchmarkCaseOwnership ownership() {
        var named = new NamedParameterJdbcTemplate(jdbc);
        var registry = currentRegistry();
        return new BenchmarkCaseOwnershipAdapter(new BenchmarkSourceOwnerAccess(registry, new RunWorkerQueueRepositoryImpl(named, registry, mock(WorkerSettingQueries.class))));
    }

    private BenchmarkRunService service() {
        return service(true);
    }

    private BenchmarkRunService service(boolean requireCatalogOutsideTransaction) {
        var json = new ObjectMapper();
        var flows = mock(WorkflowRepository.class);
        var parser = mock(FlowYamlParser.class);
        var paths = mock(MultirepoFlowPathService.class);
        var models = mock(RunModelResolutionService.class);
        var env = mock(AiInstructionEnvVarScanner.class);
        var gates = mock(ExternalGateBindingService.class);
        var flow = FlowModel.builder().nodes(List.of()).build();
        when(flows.findFirstByCanonicalName("reference@1")).thenReturn(Optional.of(referenceFlow));
        when(flows.findFirstByCanonicalName("challenger@1")).thenReturn(Optional.of(challengerFlow));
        when(parser.parse("yaml")).thenReturn(flow);
        when(paths.extractProjectPathAliases(flow)).thenReturn(Set.of());
        when(env.collectRequiredEnvVars(flow)).thenReturn(Set.of());
        when(models.loadModels("qwen")).thenAnswer(call -> {
            if (requireCatalogOutsideTransaction) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            }
            return List.copyOf(availableModels);
        });
        var snapshots = new CatalogExecutionSnapshots(mock(SkillVersionQueries.class), mock(SubagentVersionQueries.class), flows,
                new SkillPackageService(CatalogTextLength.CODE_POINTS), parser,
                new JsonPayloads(new ObjectMapper().findAndRegisterModules()), jdbc, mock(CatalogOperationLeaseStore.class));
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(transaction.getTransactionManager());
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(snapshots);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(advice);
        catalogSnapshots = (CatalogExecutionSnapshots) proxy.getProxy();
        return new BenchmarkRunService(jdbc, baskets, new BenchmarkSourceRunsService(runs, null), flows, parser, paths, json,
                new BenchmarkJudgeDefaults(json), mock(BenchmarkJudgeCatalog.class), models, env, gates,
                projectRepository(), ownership(), catalogSnapshots);
    }

    private BenchmarkRunService.DraftRequest config() {
        return new BenchmarkRunService.DraftRequest(basketId, "reference@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), null);
    }
}

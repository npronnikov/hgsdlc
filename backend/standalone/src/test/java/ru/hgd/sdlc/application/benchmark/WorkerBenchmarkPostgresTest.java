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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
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
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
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
import ru.hgd.sdlc.application.execution.support.RunCheckoutPlan;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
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
        service.setCaseOwnership(ownership());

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
                new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))), mock(OwnedRunWorkspaceTxService.class));
        var preparation = mock(RunCreationPreparationService.class);
        when(preparation.prepareBenchmarkRun(any(), any())).thenReturn(candidateCreation(UUID.randomUUID()));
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
        verify(preparation).prepareBenchmarkRun(any(), any());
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
            when(preparation.prepareBenchmarkRun(any(), any())).thenAnswer(call -> {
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
                new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))));
        var pending = judge.pending(workerId).getFirst();
        var claim = transaction.execute(ignored -> judge.claim(pending, owner)).orElseThrow();
        var attempt = transaction.execute(ignored -> judge.startAttempt(claim));
        transaction.executeWithoutResult(ignored -> judge.finish(claim, attempt,
                new BenchmarkJudgeResult("{}", null, "{\"verdict\":\"PASS\"}", null)));

        var json = new ObjectMapper();
        var reports = new BenchmarkReportService(jdbc, json, service, transaction.getTransactionManager(),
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
        }).when(preparation).prepareBenchmarkRun(any(), any());
        var dispatcher = dispatcher(dispatch, preparation, mock(OwnedBenchmarkCheckout.class));

        dispatcher.tick();
        var item = dispatch.pending(workerId).getFirst();
        assertThat(item.benchmarkRunId()).isEqualTo(created.id());
        assertThat(item.candidateRunId()).isNull();

        var candidate = UUID.randomUUID();
        doReturn(candidateCreation(candidate)).when(preparation).prepareBenchmarkRun(any(), any());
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
                new ObjectMapper());
        service.setCaseOwnership(ownership());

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
        var service = new BenchmarkBasketService(jdbc, new BenchmarkSourceRunsService(runs, repositories), new ObjectMapper());
        var ownership = ownership();
        service.setCaseOwnership(ownership);
        var beans = new StaticListableBeanFactory(Map.of("worker", worker));
        var workspaceAccess = new BenchmarkSourceWorkspace(ownership,
                beans.getBeanProvider(WorkerRegistrationSession.class), paths(), processes);
        var authorization = mock(ru.hgd.sdlc.application.project.port.in.ProjectAccess.class);
        var users = mock(UserRepository.class);
        var actor = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.FLOW_CONFIGURATOR).enabled(true).build();
        var run = sourceRun();
        run.setProjectId(project);
        run.setLaunchSource(RunLaunchSource.RUN_CONSOLE);
        when(runs.findById(source)).thenReturn(Optional.of(run));
        when(users.findById(actor.getId())).thenReturn(Optional.of(actor));
        var inspector = new BenchmarkSourceInspector(new BenchmarkSourceRunsService(runs, repositories), paths(),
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
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("worker", worker);
        beans.registerSingleton("activities", new RunActivityRegistry());
        var dispatcher = new OwnedBenchmarkDispatcher(beans.getBeanProvider(WorkerRegistrationSession.class),
                beans.getBeanProvider(OwnedRunDispatcher.class), beans.getBeanProvider(RunActivityRegistry.class),
                dispatch, new BenchmarkWorkDispatcher(Runnable::run, settings), new BenchmarkSourceRunsService(runs, null), null, checkout, null,
                new ObjectMapper());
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
        var registry = new WorkerRegistryRepositoryImpl(named);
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
        var gates = new BenchmarkGateOwnership(jdbc, new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))));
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

    private OwnedBenchmarkDispatchRepository candidateDispatch(OwnedRunWorkspaceTxService state) {
        return new OwnedBenchmarkDispatchRepository(jdbc, projectRepository(),
                new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))), state);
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
        when(preparation.prepareBenchmarkRun(any(), any())).thenCallRealMethod();
    }

    private OwnedBenchmarkDispatcher dispatcher(OwnedBenchmarkDispatchRepository dispatch,
            RunCreationPreparationService preparation, OwnedBenchmarkCheckout checkout) {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("worker", worker);
        beans.registerSingleton("activities", new RunActivityRegistry());
        var settings = mock(SettingsService.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(transaction.getTransactionManager());
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(dispatch);
        proxy.addAdvice(transactions);
        return new OwnedBenchmarkDispatcher(beans.getBeanProvider(WorkerRegistrationSession.class),
                beans.getBeanProvider(OwnedRunDispatcher.class), beans.getBeanProvider(RunActivityRegistry.class),
                (OwnedBenchmarkDispatchRepository) proxy.getProxy(), new BenchmarkWorkDispatcher(Runnable::run, settings),
                new BenchmarkSourceRunsService(runs, mock(RunRepositoryRepository.class)), preparation, checkout, null, new ObjectMapper());
    }

    private PreparedRunCreation candidateCreation(UUID candidate) {
        return new PreparedRunCreation(candidate, ignored -> {
            jdbc.update("""
                    INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                        current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                    VALUES (?,?,'main','reference@1','{}','CREATED','done','test','actor',now(),?,
                        'REQUIRE_ALL_GATES','BENCHMARK',?)
                    """, candidate, project, "bench-" + candidate, workerId);
            return RunEntity.builder().id(candidate).build();
        }, () -> {}, () -> null);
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
                new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))));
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
                new WorkerOwnerAdmissionService(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(jdbc))));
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
        return RunEntity.builder().id(source).status(RunStatus.COMPLETED).flowSnapshotJson("{}")
                .workspaceRoot(workspace.resolve("runs").resolve(source.toString()).toString()).build();
    }

    private RunWorkspacePaths paths() {
        return new RunWorkspacePaths(null, null);
    }

    private BenchmarkCaseOwnership ownership() {
        var named = new NamedParameterJdbcTemplate(jdbc);
        var registry = new WorkerRegistryRepositoryImpl(named);
        return new BenchmarkCaseOwnershipAdapter(new BenchmarkSourceOwnerAccess(registry, new RunWorkerQueueRepositoryImpl(named, registry)));
    }

    private BenchmarkRunService service() {
        var json = new ObjectMapper();
        var flows = mock(WorkflowRepository.class);
        var parser = mock(FlowYamlParser.class);
        var paths = mock(MultirepoFlowPathService.class);
        var models = mock(RunModelResolutionService.class);
        var env = mock(AiInstructionEnvVarScanner.class);
        var gates = mock(ExternalGateBindingService.class);
        var flow = FlowModel.builder().nodes(List.of()).build();
        var published = FlowVersion.builder().flowId("reference").status(FlowStatus.PUBLISHED)
                .flowYaml("yaml").codingAgent("qwen").build();
        when(flows.findFirstByCanonicalName("reference@1")).thenReturn(Optional.of(published));
        when(parser.parse("yaml")).thenReturn(flow);
        when(paths.extractProjectPathAliases(flow)).thenReturn(Set.of());
        when(env.collectRequiredEnvVars(flow)).thenReturn(Set.of());
        when(models.loadModels("qwen")).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new AcpModelInfo("model", "Model", ""));
        });
        var service = new BenchmarkRunService(jdbc, baskets, new BenchmarkSourceRunsService(runs, null), flows, parser, paths, json,
                new BenchmarkJudgeDefaults(json), mock(BenchmarkJudgeCatalog.class), models, env, gates,
                projectRepository());
        service.setCaseOwnership(ownership());
        return service;
    }

    private BenchmarkRunService.DraftRequest config() {
        return new BenchmarkRunService.DraftRequest(basketId, "reference@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), null);
    }
}

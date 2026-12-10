package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionResult;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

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
import static org.mockito.Mockito.mock;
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
        for (String phase : List.of("cutover", "schema")) {
            var liquibase = new SpringLiquibase();
            liquibase.setDataSource(ds);
            String suffix = "cutover".equals(phase) ? "-cutover" : "";
            liquibase.setChangeLog("classpath:db/changelog/db.changelog-worker-execution-v2" + suffix + ".yaml");
            liquibase.setContexts("worker-v2-" + phase);
            liquibase.afterPropertiesSet();
        }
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
                """, source, project, "bench-" + source, workspace.resolve(source.toString()).toString(), workerId);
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
        verify(baskets).checkSource(any(RunEntity.class), eq(List.of("api")),
                eq(new Identity(workerId, incarnation)), isNull());
        verify(baskets, times(1)).checkSource(any(), any(), any(), any());
        verifyNoInteractions(processes);
    }

    @Test
    void splitLaunchKeepsEachCaseOnItsOwnWorker() {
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
        var service = service();
        service.setCaseOwnership(ownership(false));

        var created = launch(service);

        assertThat(jdbc.queryForList("""
                SELECT worker_id FROM benchmark_run_cases WHERE benchmark_run_id=? ORDER BY ordinal
                """, String.class, created.id())).containsExactly(workerId, secondWorker);
        verifyNoInteractions(processes);
    }

    @Test
    void apiWithoutAnOwnerTransportCannotProbeTheLocalWorkspace() {
        var service = new BenchmarkBasketService(jdbc, runs, mock(RunRepositoryRepository.class), paths(),
                new ObjectMapper());
        service.setCaseOwnership(ownership(false));

        assertThatThrownBy(() -> service.health(source, List.of("api")))
                .isInstanceOf(RunWorkerUnavailableException.class);
        verifyNoInteractions(processes);
    }

    @Test
    void sourceHealthRunsManagedGitOnlyInTheRegisteredWorkspace() throws IOException {
        var runRoot = Files.createDirectory(workspace.resolve(source.toString()));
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
        var service = new BenchmarkBasketService(jdbc, runs, repositories, paths(), new ObjectMapper());
        service.setCaseOwnership(ownership(true));

        assertThat(service.health(source, List.of("api")).status()).isEqualTo("HEALTHY");
        verify(processes, times(5)).execute(any());
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", UUID.randomUUID(), workerId);
        assertThatThrownBy(() -> service.health(source, List.of("api")))
                .isInstanceOf(RunWorkerUnavailableException.class);
        verify(processes, times(5)).execute(any());
    }

    @Test
    void restartBetweenInspectionAndAdmissionDoesNotCreateACase() {
        var service = service();
        var prepared = service.prepareOwnedCases(basketId, 0, config(), null);
        jdbc.update("UPDATE run_workers SET incarnation_id=? WHERE worker_id=?", UUID.randomUUID(), workerId);

        assertThatThrownBy(() -> commitLaunch(service, prepared)).isInstanceOf(RunWorkerUnavailableException.class);
        assertNoLaunch();
    }

    private void mockHealthySource(UUID runId, Identity identity) {
        when(baskets.checkSource(any(RunEntity.class), eq(List.of("api")), eq(identity), isNull()))
                .thenAnswer(call -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    assertThat(call.<RunEntity>getArgument(0).getId()).isEqualTo(runId);
                    return new BenchmarkBasketService.Health(Instant.now(), "HEALTHY", null, Map.of());
                });
    }

    private BenchmarkRunService.RunView launch(BenchmarkRunService service) {
        return commitLaunch(service, service.prepareOwnedCases(basketId, 0, config(), null));
    }

    private BenchmarkRunService.RunView commitLaunch(BenchmarkRunService service,
            BenchmarkRunService.PreparedCases prepared) {
        return transaction.execute(status -> {
            service.lockPreparedOwners(prepared);
            return service.launch(benchmark, 0, config(), "actor", prepared);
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
                .workspaceRoot(workspace.resolve(source.toString()).toString()).build();
    }

    private RunWorkspacePaths paths() {
        return new RunWorkspacePaths(null, null);
    }

    private BenchmarkCaseOwnership ownership(boolean local) {
        var beans = new StaticListableBeanFactory();
        if (local) {
            beans.addBean("worker", worker);
        }
        var named = new NamedParameterJdbcTemplate(jdbc);
        var registry = new WorkerRegistryRepositoryImpl(named);
        return new BenchmarkCaseOwnership(beans.getBeanProvider(WorkerRegistrationSession.class),
                registry, new RunWorkerQueueRepositoryImpl(named, registry), paths(), processes);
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
        var service = new BenchmarkRunService(jdbc, baskets, runs, flows, parser, paths, json,
                new BenchmarkJudgeDefaults(json), mock(BenchmarkJudgeResources.class), models, env, gates);
        service.setCaseOwnership(ownership(true));
        return service;
    }

    private BenchmarkRunService.DraftRequest config() {
        return new BenchmarkRunService.DraftRequest(basketId, "reference@1", "AUTOMATIC",
                "Judge", "model", "en", "", List.of(), List.of(), null, Map.of(), Map.of(), null);
    }
}

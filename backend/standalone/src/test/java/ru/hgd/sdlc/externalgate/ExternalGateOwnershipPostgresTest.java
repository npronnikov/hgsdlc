package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateDispatchRecoveryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateDispatchRecoveryRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;

import javax.sql.DataSource;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringJUnitConfig(ExternalGateOwnershipPostgresTest.Config.class)
@Testcontainers(disabledWithoutDocker = true)
class ExternalGateOwnershipPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired WorkerRegistryRepository registry;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedRunStartupRecovery recovery;
    @Autowired ExternalGateDispatchRecoveryRepository dispatches;
    @Autowired AuditTxService audit;

    @BeforeEach
    void resetCurrentSchema() {
        reset(dispatches, audit);
        jdbc.execute("TRUNCATE runs, projects CASCADE");
        jdbc.update("DELETE FROM run_workers WHERE worker_id IN ('w1', 'w2')");
    }

    @Test
    void startupRecoversOnlyCurrentInterruptedGateOfItsOwnRunOnce() {
        var firstWorker = register("w1");
        var secondWorker = register("w2");
        var firstRun = run(firstWorker);
        var oldAttempt = dispatch(firstRun, 1);
        var current = dispatch(firstRun, 2);
        var otherWorker = dispatch(run(secondWorker), 1);
        var pendingRun = run(firstWorker);
        var pending = dispatch(pendingRun, 1);
        jdbc.update("UPDATE external_gate_execution SET status='DISPATCH_PENDING' WHERE id=?", pending);
        assertThat(queue.findDispatchable(firstWorker, pendingRun)).isEmpty();

        assertThat(recovery.reconcileBeforeReady(firstWorker)).isTrue();
        assertThat(recovery.reconcileBeforeReady(firstWorker)).isTrue();

        assertThat(status(current)).isEqualTo("DELIVERY_UNKNOWN");
        assertThat(jdbc.queryForObject("""
                SELECT error_code = 'DELIVERY_UNKNOWN' AND next_dispatch_at IS NULL AND resource_version = 1
                FROM external_gate_execution WHERE id = ?
                """, Boolean.class, current)).isTrue();
        assertThat(status(oldAttempt)).isEqualTo("DISPATCHING");
        assertThat(status(otherWorker)).isEqualTo("DISPATCHING");
        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, firstRun))
                .isEqualTo("WAITING_EXTERNAL_GATE");
        var currentAttempt = jdbc.queryForObject("SELECT node_execution_id FROM external_gate_execution WHERE id=?", UUID.class, current);
        verify(audit).appendAuditInCurrentTransaction(eq(firstRun), eq(currentAttempt), isNull(),
                eq("external_gate_delivery_unknown"), eq(ActorType.SYSTEM), eq("runtime"),
                eq(Map.of("external_gate_id", current.toString(), "reason", "worker restarted during trigger request")));
        assertThat(registry.recordSettingsApplied(firstWorker, 1, 1)).isTrue();
        assertThat(registry.markReady(firstWorker, 1)).isTrue();
        assertThat(queue.findDispatchable(firstWorker, pendingRun)).isPresent();
        assertThat(queue.findDispatchable(firstWorker, firstRun)).isEmpty();
        assertThat(status(pending)).isEqualTo("DISPATCH_PENDING");
    }

    @Test
    void replacedIncarnationAndReadyWorkerCannotRecoverAnInterruptedGate() {
        var old = register("w1");
        var gate = dispatch(run(old), 1);
        var current = new Identity(old.workerId(), UUID.randomUUID());
        assertThat(registry.replaceStarting(registration(current), old.incarnationId())).isTrue();

        recovery.reconcileBeforeReady(old);
        assertThat(status(gate)).isEqualTo("DISPATCHING");

        assertThat(registry.recordSettingsApplied(current, 1, 1)).isTrue();
        assertThat(registry.markReady(current, 1)).isTrue();
        recovery.reconcileBeforeReady(current);
        assertThat(status(gate)).isEqualTo("DISPATCHING");
        verifyNoInteractions(audit);
    }

    @Test
    void replacementAfterSelectionPreventsTheOldWorkerFromChangingTheGate() {
        var old = register("w1");
        var gate = dispatch(run(old), 1);
        var current = new Identity(old.workerId(), UUID.randomUUID());
        afterSelecting(old, () -> assertThat(registry.replaceStarting(registration(current), old.incarnationId())).isTrue());

        assertThat(recovery.reconcileBeforeReady(old)).isFalse();
        assertThat(status(gate)).isEqualTo("DISPATCHING");
        verifyNoInteractions(audit);
        assertThat(recovery.reconcileBeforeReady(current)).isTrue();
        assertThat(status(gate)).isEqualTo("DELIVERY_UNKNOWN");
    }

    @Test
    void attemptChangedAfterSelectionRejectsTheStaleClaim() {
        var worker = register("w1");
        var runId = run(worker);
        var gate = dispatch(runId, 1);
        afterSelecting(worker, () -> dispatch(runId, 2));

        assertThat(recovery.reconcileBeforeReady(worker)).isFalse();
        assertThat(status(gate)).isEqualTo("DISPATCHING");
        verifyNoInteractions(audit);
    }

    @Test
    void auditFailureRollsBackRecovery() {
        var worker = register("w1");
        var gate = dispatch(run(worker), 1);
        doThrow(new IllegalStateException("audit unavailable"))
                .when(audit).appendAuditInCurrentTransaction(any(), any(), isNull(), any(), any(), any(), any());

        assertThatThrownBy(() -> recovery.reconcileBeforeReady(worker)).hasMessage("audit unavailable");
        assertThat(status(gate)).isEqualTo("DISPATCHING");
        assertThat(jdbc.queryForObject("""
                SELECT error_code IS NULL AND next_dispatch_at IS NOT NULL AND resource_version = 0
                FROM external_gate_execution WHERE id = ?
                """, Boolean.class, gate)).isTrue();
    }

    private void afterSelecting(Identity worker, Runnable change) {
        doAnswer(call -> {
            var selected = (List<?>) call.callRealMethod();
            assertThat(selected).hasSize(1);
            change.run();
            return selected;
        }).when(dispatches).findInterruptedDispatches(eq(worker), isNull(), anyInt());
    }

    private Identity register(String workerId) {
        var identity = new Identity(workerId, UUID.randomUUID());
        assertThat(registry.insertStarting(registration(identity))).isTrue();
        return identity;
    }

    private Registration registration(Identity identity) {
        return new Registration(identity, URI.create("http://worker.test:8080"), "/workspace", "test", 1);
    }

    private UUID run(Identity identity) {
        var runId = UUID.randomUUID();
        var projectId = UUID.randomUUID();
        var teamId = UUID.randomUUID();
        var scmProvider = UUID.randomUUID();
        var bindingId = UUID.randomUUID();
        var adapterId = "jenkins@" + UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Gate Team " + teamId);
        jdbc.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                scmProvider, "Gate SCM " + scmProvider);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Gate Project " + projectId, teamId, scmProvider);
        jdbc.update("""
                INSERT INTO runs(id,project_id,worker_id,target_branch,flow_canonical_name,flow_snapshot_json,
                    checkpoint_mode,current_node_id,status,feature_request,created_by,created_at,work_branch,workspace_root,
                    gate_mode,launch_source)
                VALUES (?, ?, ?, 'main','gate@1.0',?,'PER_ATTEMPT','gate','WAITING_EXTERNAL_GATE','test',
                    'actor',now(),?,?,'REQUIRE_ALL_GATES','RUN_CONSOLE')
                """, runId, projectId, identity.workerId(), """
                {"failure_node_id":"failed","nodes":[
                    {"id":"gate","node_kind":"external_gate","on_success":{"transition":"done"},
                        "on_timeout":{"transition":"failed"}},
                    {"id":"done","node_kind":"terminal"},
                    {"id":"failed","node_kind":"terminal"}
                ]}
                """, "gate-" + runId, "/workspace/runs/" + runId);
        var yaml = "connection:\n  baseUrl: https://jenkins.example.test\n  username: test\njob:\n  path: test\n";
        jdbc.update("""
                INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,status,completion_mode,
                    completion_timeout_seconds,config_yaml,config_sha256,secret_ref,created_at,updated_at)
                VALUES (?,?,'jenkins','Test Jenkins','ACTIVE','POLLING',600,?,'x','unused',now(),now())
                """, adapterId, projectId, yaml);
        jdbc.update("""
                INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,config_sha256,
                    binding_source,bound_at,completion_mode,completion_timeout_seconds)
                VALUES (?,?,'gate',?,?,'x','AUTO_SINGLE',now(),'POLLING',600)
                """, bindingId, runId, adapterId, yaml);
        return runId;
    }

    private UUID dispatch(UUID runId, int attemptNo) {
        var attemptId = UUID.randomUUID();
        jdbc.update("UPDATE node_executions SET current_line=false WHERE run_id=? AND node_id='gate'", runId);
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line)
                VALUES (?,?,'gate','external_gate',?,'WAITING_EXTERNAL_GATE',now(),true)
                """, attemptId, runId, attemptNo);
        var gateId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,adapter_id,
                    provider_type,completion_mode,status,deadline_at,started_at,next_dispatch_at,updated_at)
                SELECT ?,?,?,'gate',id,adapter_id,'jenkins','POLLING','DISPATCHING',now()+interval '10 minutes',
                    now(),now(),now() FROM run_external_gate_binding WHERE run_id=? AND node_id='gate'
                """, gateId, runId, attemptId, runId);
        return gateId;
    }

    private String status(UUID gateId) {
        return jdbc.queryForObject("SELECT status FROM external_gate_execution WHERE id = ?", String.class, gateId);
    }

    @Configuration(proxyBeanMethods = false)
    @Import({OwnedRunStartupRecovery.class, WorkerRegistryRepositoryImpl.class, RunWorkerQueueRepositoryImpl.class,
            ExternalGateDispatchRecovery.class})
    static class Config {
        @Bean DataSource dataSource() {
            var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            WorkerSchemaTestDatabase.migrate(source);
            return source;
        }

        @Bean NamedParameterJdbcTemplate jdbc(DataSource dataSource) {
            return new NamedParameterJdbcTemplate(dataSource);
        }

        @Bean JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean PlatformTransactionManager transactions(DataSource dataSource) {
            return new JdbcTransactionManager(dataSource);
        }

        @Bean ExternalGateDispatchRecoveryRepository dispatches(NamedParameterJdbcTemplate jdbc) {
            return spy(new ExternalGateDispatchRecoveryRepositoryImpl(jdbc, mock(RunChangeRecorder.class)));
        }

        @Bean OwnedExternalGateCallbackRepository callbacks(JdbcTemplate jdbc) {
            return new OwnedExternalGateCallbackRepositoryImpl(jdbc, mock(RunChangeRecorder.class));
        }

        @Bean AuditTxService audit() { return mock(AuditTxService.class); }
        @Bean SettingsRepository settings() { return mock(SettingsRepository.class); }
        @Bean OwnedRunRecoveryState state() { return mock(OwnedRunRecoveryState.class); }
        @Bean PublishPipelineTxService publish() { return mock(PublishPipelineTxService.class); }
        @Bean OwnedRunStopFinalizer stops() { return mock(OwnedRunStopFinalizer.class); }
        @Bean DebugContinuationTxService debugContinuations() { return mock(DebugContinuationTxService.class); }
        @Bean CatalogExecutionSnapshots catalogSnapshots() { return mock(CatalogExecutionSnapshots.class); }
    }
}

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
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateDispatchRecoveryRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.execution.ActorType;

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
    @Autowired OwnedRunStartupRecovery recovery;
    @Autowired ExternalGateDispatchRecoveryRepository dispatches;
    @Autowired AuditTxService audit;

    @BeforeEach
    void startFromIndependentSchema() {
        reset(dispatches, audit);
        jdbc.execute("""
                DROP SCHEMA public CASCADE;
                CREATE SCHEMA public;
                CREATE TABLE run_workers (
                    worker_id text PRIMARY KEY, incarnation_id uuid NOT NULL, endpoint_uri text NOT NULL,
                    state text NOT NULL, last_heartbeat_at timestamptz NOT NULL, capacity integer NOT NULL,
                    workspace_root text NOT NULL, execution_profile_key text NOT NULL,
                    settings_applied_revision bigint NOT NULL DEFAULT -1, schedule_leader boolean NOT NULL DEFAULT false,
                    settings_apply_json text, workspace_binding_id uuid,
                    operator_shutdown_requested_at timestamptz, operator_shutdown_requested_by varchar(128),
                    operator_shutdown_completed_at timestamptz, platform_shutdown_started_at timestamptz,
                    recovery_problem_json text, recovery_confirmations_json text
                );
                CREATE TABLE runs (
                    id uuid PRIMARY KEY, worker_id text NOT NULL REFERENCES run_workers(worker_id),
                    resource_version bigint NOT NULL DEFAULT 0, current_node_id text NOT NULL, status text NOT NULL,
                    debug_continuation_epoch bigint NOT NULL DEFAULT 0,
                    schedule_id uuid, external_gate_retry_reserved_at timestamptz
                );
                CREATE TABLE debug_continuations (run_id uuid NOT NULL, status text NOT NULL);
                CREATE TABLE node_executions (
                    id uuid PRIMARY KEY, run_id uuid NOT NULL REFERENCES runs(id), node_id text NOT NULL,
                    attempt_no integer NOT NULL
                );
                CREATE TABLE external_gate_execution (
                    id uuid PRIMARY KEY, run_id uuid NOT NULL REFERENCES runs(id),
                    node_execution_id uuid NOT NULL REFERENCES node_executions(id), node_id text NOT NULL,
                    status text NOT NULL, debug_continuation_epoch bigint NOT NULL DEFAULT 0,
                    next_dispatch_at timestamptz, error_code text, updated_at timestamptz NOT NULL,
                    resource_version bigint NOT NULL DEFAULT 0
                );
                """);
    }

    @Test
    void startupRecoversOnlyCurrentInterruptedGateOfItsOwnRunOnce() {
        var firstWorker = register("w1");
        var secondWorker = register("w2");
        var firstRun = run(firstWorker);
        var oldAttempt = dispatch(firstRun, 1);
        var current = dispatch(firstRun, 2);
        var otherWorker = dispatch(run(secondWorker), 1);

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
        verify(audit).appendAuditInCurrentTransaction(eq(firstRun), any(), isNull(),
                eq("external_gate_delivery_unknown"), eq(ActorType.SYSTEM), eq("runtime"),
                eq(Map.of("external_gate_id", current.toString(), "reason", "worker restarted during trigger request")));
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
        jdbc.update("INSERT INTO runs (id, worker_id, current_node_id, status) VALUES (?, ?, 'gate', 'WAITING_EXTERNAL_GATE')",
                runId, identity.workerId());
        return runId;
    }

    private UUID dispatch(UUID runId, int attemptNo) {
        var attemptId = UUID.randomUUID();
        jdbc.update("INSERT INTO node_executions (id, run_id, node_id, attempt_no) VALUES (?, ?, 'gate', ?)",
                attemptId, runId, attemptNo);
        var gateId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO external_gate_execution (id, run_id, node_execution_id, node_id, status,
                    next_dispatch_at, updated_at) VALUES (?, ?, ?, 'gate', 'DISPATCHING', now(), now())
                """, gateId, runId, attemptId);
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
            return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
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

        @Bean AuditTxService audit() { return mock(AuditTxService.class); }
        @Bean SettingsRepository settings() { return mock(SettingsRepository.class); }
        @Bean OwnedRunRecoveryState state() { return mock(OwnedRunRecoveryState.class); }
        @Bean PublishPipelineTxService publish() { return mock(PublishPipelineTxService.class); }
        @Bean OwnedRunStopFinalizer stops() { return mock(OwnedRunStopFinalizer.class); }
        @Bean DebugContinuationTxService debugContinuations() { return mock(DebugContinuationTxService.class); }
        @Bean CatalogExecutionSnapshots catalogSnapshots() { return mock(CatalogExecutionSnapshots.class); }
    }
}

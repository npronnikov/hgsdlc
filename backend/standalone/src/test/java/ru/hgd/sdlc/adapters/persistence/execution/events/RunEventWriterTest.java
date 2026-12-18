package ru.hgd.sdlc.adapters.persistence.execution.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.GateInstanceJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.GateInstanceRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.NodeExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedGateInputRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedRunCreationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunRepositoryImpl;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.bootstrap.RunEventPublicationConfiguration;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import jakarta.persistence.EntityManager;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = RunEventWriterTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.datasource.url=jdbc:h2:mem:run-events-writer;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "spring.datasource.username=sa", "spring.datasource.password=",
                "spring.jpa.hibernate.ddl-auto=none", "spring.liquibase.enabled=true",
                "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.yaml",
                "management.endpoint.health.group.readiness.include=db",
                "hgsdlc.application.role=standalone"})
class RunEventWriterTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionNodeExecutionRepository attempts;
    @Autowired ExecutionGateInstanceRepository gates;
    @Autowired OwnedRunCreationRepository creation;
    @Autowired OwnedGateInputRepository gateInput;
    @Autowired EntityManager entityManager;
    @Autowired Receiver receiver;
    @Autowired ObjectMapper mapper;
    @Autowired Environment environment;

    private TransactionTemplate tx;
    private TransactionTemplate inner;
    private String workerId;
    private UUID projectId;
    private Connection listener1;
    private Connection listener2;

    @BeforeEach
    void setUp() throws Exception {
        tx = new TransactionTemplate(transactions);
        inner = new TransactionTemplate(transactions);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        workerId = "event-writer-" + UUID.randomUUID();
        projectId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://worker.invalid', 'READY', CURRENT_TIMESTAMP, 1, '/workspace', 'fixture')
                """, workerId, UUID.randomUUID());
        receiver.events.clear();
        try (Connection connection = dataSource.getConnection()) {
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                listener1 = listen();
                listener2 = listen();
            }
        }
    }

    @AfterEach
    void closeListeners() throws Exception {
        if (listener1 != null) listener1.close();
        if (listener2 != null) listener2.close();
    }

    @Test
    void nativeCreationAndManagedUpdatesShareOneRevisionWithoutChangingExecutionFence() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            creation.insertRun(run(runId), workerId);
            attempts.save(attempt(attemptId, runId));
            gates.save(gate(gateId, runId, attemptId));
            entityManager.flush();
            assertThat(receiver.events).isEmpty();
            assertThat(revision(runId)).isNull();
        });
        assertThat(revision(runId)).isEqualTo(1);
        assertThat(runVersion(runId)).isZero();
        assertOnly(runId, 1, RunChangeKind.CREATED, RunChangeKind.ATTEMPT_CHANGED, RunChangeKind.GATE_CHANGED);

        tx.executeWithoutResult(status -> {
            runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING);
            entityManager.flush();
            attempts.findById(attemptId).orElseThrow().setStatus(NodeExecutionStatus.RUNNING);
            gates.findById(gateId).orElseThrow().setStatus(GateStatus.APPROVED);
        });
        assertThat(revision(runId)).isEqualTo(2);
        assertThat(runVersion(runId)).isEqualTo(1);
        assertOnly(runId, 2, RunChangeKind.RUN_CHANGED, RunChangeKind.ATTEMPT_CHANGED, RunChangeKind.GATE_CHANGED);

        tx.executeWithoutResult(status -> gates.findById(gateId).orElseThrow().setStatus(GateStatus.APPROVED));
        assertThat(revision(runId)).isEqualTo(2);
        assertThat(drain()).isEmpty();
        tx.executeWithoutResult(status -> gates.findById(gateId).orElseThrow().setStatus(GateStatus.REVIEW_IN_PROGRESS));
        assertThat(revision(runId)).isEqualTo(3);
        assertThat(runVersion(runId)).isEqualTo(1);
        assertOnly(runId, 3, RunChangeKind.GATE_CHANGED);
    }

    @Test
    void guardedNativeGateAndAcpReplayDoNotAdvanceRevision() throws Exception {
        UUID runId = create();
        UUID attemptId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            attempts.save(attempt(attemptId, runId));
            gates.save(gate(gateId, runId, attemptId));
            entityManager.flush();
            assertThat(gateInput.markPendingGate(runId, gateId)).isTrue();
            assertThat(runs.recordAcpProcess(runId, AcpProcessStatus.ACTIVE, 17L, NOW, NOW, "command-not-in-event")).isOne();
            runs.recordOwnedTokenUsage(runId, "{}");
        });
        assertOnly(runId, 2, RunChangeKind.GATE_CHANGED, RunChangeKind.ATTEMPT_CHANGED, RunChangeKind.RUN_CHANGED);
        tx.executeWithoutResult(status -> {
            assertThat(gateInput.markPendingGate(runId, gateId)).isFalse();
            assertThat(runs.recordAcpProcess(runId, AcpProcessStatus.ACTIVE, 17L, NOW, NOW, "command-not-in-event")).isOne();
            runs.recordOwnedTokenUsage(runId, "{}");
        });
        assertThat(revision(runId)).isEqualTo(2);
        assertThat(drain()).isEmpty();
        tx.executeWithoutResult(status -> assertThat(gateInput.clearPendingGate(runId, gateId)).isTrue());
        assertOnly(runId, 3, RunChangeKind.GATE_CHANGED);
    }

    @Test
    void rollbackAndRequiresNewHaveIndependentChanges() throws Exception {
        UUID runId = create();
        UUID innerRunId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING);
            entityManager.flush();
            status.setRollbackOnly();
        });
        assertThat(revision(runId)).isEqualTo(1);
        assertThat(drain()).isEmpty();
        tx.executeWithoutResult(status -> {
            runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING);
            inner.executeWithoutResult(nested -> creation.insertRun(run(innerRunId), workerId));
            status.setRollbackOnly();
        });
        assertThat(revision(runId)).isEqualTo(1);
        assertOnly(innerRunId, 1, RunChangeKind.CREATED);
        tx.executeWithoutResult(status -> {
            runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING);
            inner.executeWithoutResult(nested -> {
                runs.findById(innerRunId).orElseThrow().setStatus(RunStatus.RUNNING);
                entityManager.flush();
                nested.setRollbackOnly();
            });
        });
        assertThat(revision(innerRunId)).isEqualTo(1);
        assertOnly(runId, 2, RunChangeKind.RUN_CHANGED);
    }

    @Test
    void concurrentAttemptWritersAdvanceOneMonotoneRevisionEach() throws Exception {
        UUID runId = create();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            attempts.save(attempt(first, runId));
            attempts.save(attempt(second, runId));
        });
        assertOnly(runId, 2, RunChangeKind.ATTEMPT_CHANGED);
        var bothFlushed = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var tasks = List.of(first, second).stream().map(id -> workers.submit(() -> tx.executeWithoutResult(status -> {
                attempts.findById(id).orElseThrow().setStatus(NodeExecutionStatus.RUNNING);
                entityManager.flush();
                bothFlushed.countDown();
                try {
                    if (!bothFlushed.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent writes did not reach commit");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }))).toList();
            for (var task : tasks) task.get(15, TimeUnit.SECONDS);
        }
        assertThat(revision(runId)).isEqualTo(4);
        assertThat(drain()).filteredOn(event -> event.runId().equals(runId)).extracting(RunChangedEvent::revision)
                .containsExactlyInAnyOrder(3L, 4L);
        assertThat(runVersion(runId)).isZero();
    }

    @Test
    void initializesRevisionForRunCreatedByOlderWriter() throws Exception {
        UUID runId = create();
        jdbc.update("DELETE FROM run_read_revisions WHERE run_id = ?", runId);
        tx.executeWithoutResult(status -> runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING));
        assertThat(revision(runId)).isEqualTo(1);
        assertThat(runVersion(runId)).isEqualTo(1);
        assertOnly(runId, 1, RunChangeKind.RUN_CHANGED);
    }

    @Test
    void failedRevisionPublicationRollsBackAlreadyFlushedBusinessState() throws Exception {
        UUID runId = create();
        jdbc.execute("ALTER TABLE run_read_revisions ADD CONSTRAINT event_writer_limit CHECK (run_id <> CAST('"
                + runId + "' AS UUID) OR revision <= 1)");
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                runs.findById(runId).orElseThrow().setStatus(RunStatus.RUNNING);
                entityManager.flush();
            })).isInstanceOf(RuntimeException.class);
            assertThat(revision(runId)).isEqualTo(1);
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(RunStatus.CREATED);
            assertThat(runVersion(runId)).isZero();
            assertThat(drain()).isEmpty();
        } finally {
            jdbc.execute("ALTER TABLE run_read_revisions DROP CONSTRAINT event_writer_limit");
        }
    }

    @Test
    void purgeProducesNextRevisionAndRemovesItsRevisionRowInOneTransaction() throws Exception {
        UUID runId = create();
        tx.executeWithoutResult(status -> {
            runs.deleteByIdIn(List.of(runId));
            status.setRollbackOnly();
        });
        assertThat(revision(runId)).isEqualTo(1);
        assertThat(drain()).isEmpty();
        tx.executeWithoutResult(status -> runs.deleteByIdIn(List.of(runId)));
        assertThat(revision(runId)).isNull();
        assertOnly(runId, 2, RunChangeKind.REMOVED);
        tx.executeWithoutResult(status -> runs.deleteByIdIn(List.of(runId)));
        assertThat(drain()).isEmpty();
    }

    private UUID create() throws Exception {
        UUID runId = UUID.randomUUID();
        tx.executeWithoutResult(status -> creation.insertRun(run(runId), workerId));
        assertOnly(runId, 1, RunChangeKind.CREATED);
        return runId;
    }

    private RunEntity run(UUID runId) {
        return RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("fixture@1").flowSnapshotJson("{}").status(RunStatus.CREATED)
                .currentNodeId("start").featureRequest("prompt-not-in-event").createdBy("test")
                .createdAt(NOW).workspaceRoot("/workspace/" + runId).build();
    }

    private NodeExecutionEntity attempt(UUID attemptId, UUID runId) {
        return NodeExecutionEntity.builder().id(attemptId).runId(runId).nodeId(attemptId.toString())
                .nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.CREATED).startedAt(NOW).build();
    }

    private GateInstanceEntity gate(UUID gateId, UUID runId, UUID attemptId) {
        return GateInstanceEntity.builder().id(gateId).runId(runId).nodeExecutionId(attemptId)
                .nodeId("gate").gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .openedAt(NOW).build();
    }

    private Long revision(UUID runId) {
        return jdbc.queryForList("SELECT revision FROM run_read_revisions WHERE run_id = ?", Long.class, runId)
                .stream().findFirst().orElse(null);
    }

    private long runVersion(UUID runId) {
        return jdbc.queryForObject("SELECT resource_version FROM runs WHERE id = ?", Long.class, runId);
    }

    private Connection listen() throws Exception {
        // LISTEN state survives a logical pool close, so use independent physical sessions.
        Connection connection = DriverManager.getConnection(environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        connection.setAutoCommit(true);
        try (var statement = connection.createStatement()) {
            statement.execute("LISTEN " + RunChangedEvent.CHANNEL);
        }
        return connection;
    }

    private List<RunChangedEvent> notifications(Connection listener) throws Exception {
        var pg = listener.unwrap(PGConnection.class);
        var events = new ArrayList<RunChangedEvent>();
        PGNotification[] notices = pg.getNotifications(300);
        while (notices != null && notices.length > 0) {
            for (PGNotification notice : notices) {
                assertThat(notice.getParameter()).doesNotContain("prompt-not-in-event", "command-not-in-event", "workspace");
                events.add(mapper.readValue(notice.getParameter(), RunChangedEvent.class));
            }
            notices = pg.getNotifications(50);
        }
        return events;
    }

    private List<RunChangedEvent> drain() throws Exception {
        if (listener1 != null) {
            var first = notifications(listener1);
            var second = notifications(listener2);
            assertThat(second).containsExactlyElementsOf(first);
            if ("api".equals(environment.getProperty("hgsdlc.application.role"))) {
                assertThat(receiver.events).isEmpty(); // split writers never loop back through Spring Events
                return first;
            }
            assertThat(first).isEmpty(); // standalone PostgreSQL uses only local events
        }
        var events = List.copyOf(receiver.events);
        receiver.events.clear();
        return events;
    }

    private void assertOnly(UUID runId, long revision, RunChangeKind... kinds) throws Exception {
        assertThat(drain()).singleElement().satisfies(event -> {
            assertThat(event.runId()).isEqualTo(runId);
            assertThat(event.projectId()).isEqualTo(projectId);
            assertThat(event.revision()).isEqualTo(revision);
            assertThat(event.changes()).containsExactlyInAnyOrder(kinds);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan({"ru.hgd.sdlc.domain", "ru.hgd.sdlc.adapters.persistence.project"})
    @EnableJpaRepositories("ru.hgd.sdlc.adapters.persistence.execution")
    @Import({RunEventPublicationConfiguration.class, OwnedRunCreationRepositoryImpl.class, OwnedGateInputRepositoryImpl.class})
    static class Config {
        @Bean ExecutionRunRepository runs(RunJpaRepository repository, EntityManager entityManager, RunChangeRecorder changes) {
            return new RunRepositoryImpl(repository, entityManager, changes);
        }
        @Bean ExecutionNodeExecutionRepository attempts(NodeExecutionJpaRepository repository, RunChangeRecorder changes) {
            return new NodeExecutionRepositoryImpl(repository, changes);
        }
        @Bean ExecutionGateInstanceRepository gates(GateInstanceJpaRepository repository) {
            return new GateInstanceRepositoryImpl(repository);
        }
        @Bean Receiver receiver() { return new Receiver(); }
    }

    static final class Receiver {
        private final List<RunChangedEvent> events = new CopyOnWriteArrayList<>();
        @TransactionalEventListener
        public void receive(RunChangedEvent event) { events.add(event); }
    }
}

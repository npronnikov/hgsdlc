package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadState;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.externalgate.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService.AcceptResult.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class ExternalGateJournalPostgresTest extends RuntimeIntegrationTestBase {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @TempDir static Path volume;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.setQueuePollInterval(source, Duration.ofHours(1));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
    }

    private static final String FLOW = """
            {"failure_node_id":"failed","nodes":[
                {"id":"gate","node_kind":"external_gate","on_success":{"transition":"done"},
                    "on_timeout":{"transition":"failed"}},
                {"id":"done","node_kind":"terminal"},
                {"id":"failed","node_kind":"terminal"}
            ]}
            """;
    private static final String ADAPTER_ID = "jenkins@race";
    private static final String YAML = "connection:\n  baseUrl: https://jenkins.example.test\n  username: test\njob:\n  path: test\n";

    @Autowired ExternalGateCallbackService callbacks;
    @Autowired ExternalGateExchangeJournal journal;
    @Autowired ExternalGateExecutionRepository executions;
    @Autowired RunExternalGateBindingRepository bindings;
    @Autowired ExternalAdapterConfigRepository adapters;
    @Autowired ExternalGateCallbackRepository callbackRows;
    @Autowired OwnedExternalGateCallbackRepository ownedCallbacks;
    @Autowired OwnedExternalGateCallbackResolver resolver;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired WorkerRegistrationSession worker;
    @Autowired ExternalGateProperties properties;
    @Autowired SecretStorePort secrets;
    @Autowired PlatformTransactionManager transactionManager;
    @SpyBean ExternalGateExchangeRepository exchanges;
    @MockBean RunWakeUseCase wake;
    @MockBean ExternalHttpTransportPort transport;
    private UUID projectId;
    private UUID runId;
    private UUID gateId;
    private String token;

    @BeforeEach void setupGate() {
        jdbcTemplate.execute("TRUNCATE flows, runs, external_adapter_config CASCADE");
        resetRuntimeData();
        properties.setMaxExchanges(100);
        projectId = createProject("https://example.test/repo.git").getId();
        var now = Instant.now();
        var issued = new ExternalGateCallbackTokenService().issue();
        token = "Bearer " + issued.plaintext();
        adapters.save(ExternalAdapterConfigEntity.builder().id(ADAPTER_ID).projectId(projectId)
                .providerType("jenkins").displayName("Race").status(ExternalAdapterStatus.ACTIVE)
                .completionMode(ExternalGateCompletionMode.CALLBACK).completionTimeoutSeconds(600)
                .callbackTokenHash(issued.hash()).callbackTokenIssuedAt(now)
                .configYaml(YAML).configSha256("x").secretRef(secrets.store("test-jenkins-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .createdAt(now).updatedAt(now).build());
        var gate = newGate("main");
        runId = gate.runId();
        gateId = gate.gateId();
        clearInvocations(wake);
    }

    private GateFixture newGate(String branch) {
        Instant now = Instant.now();
        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch(branch).flowCanonicalName("gate@test").flowSnapshotJson(FLOW)
                .checkpointMode("PER_ATTEMPT").aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL).status(RunStatus.WAITING_EXTERNAL_GATE)
                .currentNodeId("gate").featureRequest("test").createdBy("test").createdAt(now)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES).build());
        UUID binding = bindings.save(RunExternalGateBindingEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("gate").adapterId(ADAPTER_ID).configYaml(YAML).configSha256("x")
                .completionMode(ExternalGateCompletionMode.CALLBACK).completionTimeoutSeconds(600)
                .bindingSource("AUTO_SINGLE").boundAt(now).build()).getId();
        UUID attempt = persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("gate").nodeKind("external_gate").attemptNo(1).currentLine(true)
                .status(NodeExecutionStatus.WAITING_EXTERNAL_GATE).startedAt(now).build()).getId();
        UUID id = executions.save(ExternalGateExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(attempt).nodeId("gate").bindingId(binding).adapterId(ADAPTER_ID)
                .providerType("jenkins").completionMode(ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING).deadlineAt(now.plusSeconds(600)).startedAt(now).build()).getId();
        return new GateFixture(run.getId(), id);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void concurrentDuplicateCallbacksHaveOneEventAndOneDurableResult(boolean generic) throws Exception {
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(ownedCallbacks.findResult(gateId).isPresent());
            return null;
        }).when(wake).wakeAfterCommit(runId);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<ExternalGateCallbackService.Accepted> delivery = () -> {
                start.await(10, TimeUnit.SECONDS);
                return deliver("same", generic);
            };
            var a = pool.submit(delivery);
            var b = pool.submit(delivery);
            var results = List.of(a.get(15, TimeUnit.SECONDS).result(), b.get(15, TimeUnit.SECONDS).result());
            assertTrue(results.containsAll(List.of(ACCEPTED, DUPLICATE)));
        }
        var entries = exchanges.findByExecutionIdOrderBySequenceNo(gateId);
        assertEquals(1, entries.size());
        assertEquals(1, entries.getFirst().getDuplicateCount());
        assertEquals(entries.getFirst().getId(), executions.findById(gateId).orElseThrow().getTerminalExchangeId());
        assertTrue(ownedCallbacks.findResult(gateId).isPresent());
        verify(wake).wakeAfterCommit(runId);
        assertEquals(generic ? 1 : 0, jdbcTemplate.queryForObject(
                "select count(*) from external_gate_callback where execution_id = ?", Integer.class, gateId));
    }

    @Test void mixedWritersAllocateDistinctIncreasingNumbers() throws Exception {
        var start = new CyclicBarrier(12);
        try (var pool = Executors.newFixedThreadPool(12)) {
            var tasks = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 12; i++) {
                int index = i;
                tasks.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    if (index % 2 == 0) deliver("event-" + index, true);
                    else journal.appendExchange(outbound(gateId));
                    return null;
                }));
            }
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        }
        var entries = exchanges.findByExecutionIdOrderBySequenceNo(gateId);
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 12).boxed().toList(),
                entries.stream().map(ExternalGateExchangeEntity::getSequenceNo).toList());
        assertEquals(1, entries.stream().filter(entry -> "TERMINAL".equals(entry.getObservation())).count());
        assertEquals(6, jdbcTemplate.queryForObject("select count(*) from external_gate_callback where execution_id=?", Integer.class, gateId));
        verify(wake).wakeAfterCommit(runId);
    }

    @Test void journalFailureRollsBackGenericCallbackAndRetryCanResolve() {
        long before = externalGateRevision();
        doThrow(new IllegalStateException("injected exchange failure")).when(exchanges).save(any());
        assertThrows(org.springframework.dao.InvalidDataAccessApiUsageException.class, () -> deliver("failed-write", true));
        assertTrue(callbackRows.findByExecutionIdAndDedupeKey(gateId, "failed-write").isEmpty());
        assertTrue(exchanges.findByExecutionIdOrderBySequenceNo(gateId).isEmpty());
        assertTrue(ownedCallbacks.findResult(gateId).isEmpty());
        assertEquals(before, externalGateRevision());
        verifyNoInteractions(wake);
        doCallRealMethod().when(exchanges).save(any());
        assertEquals(ACCEPTED, deliver("failed-write", true).result());
        assertTrue(ownedCallbacks.findResult(gateId).isPresent());
        verify(wake).wakeAfterCommit(runId);
        assertTrue(externalGateRevision() > before);
    }

    @Test void exchangeInsertUpdateAndDeleteInvalidateOnlyExternalGate() {
        long initial = externalGateRevision();
        long gate = sectionRevision("gate");
        journal.appendExchange(outbound(gateId));
        long inserted = externalGateRevision();
        assertTrue(inserted > initial);
        var exchange = exchanges.findByExecutionIdOrderBySequenceNo(gateId).getFirst();
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            var managed = exchanges.findById(exchange.getId()).orElseThrow();
            managed.setDuplicateCount(1);
        });
        long updated = externalGateRevision();
        assertTrue(updated > inserted);
        tx.executeWithoutResult(status -> {
            exchanges.deleteById(exchange.getId());
            status.setRollbackOnly();
        });
        assertEquals(updated, externalGateRevision());
        exchanges.deleteById(exchange.getId());
        assertTrue(externalGateRevision() > updated);
        assertEquals(gate, sectionRevision("gate"));
    }

    private long externalGateRevision() {
        return sectionRevision("externalGate");
    }

    private long sectionRevision(String section) {
        return jdbcTemplate.queryForObject("""
                SELECT revision, read_state_json FROM run_read_revisions WHERE run_id=?
                """, (rs, row) -> RunReadState.read(runId, rs.getLong(1), rs.getString(2)).orElseThrow()
                .sectionRevisions().get(section), runId);
    }

    @Test void replayAfterJournalCommitCanResolveWithoutInsertingAgain() {
        doThrow(new IllegalStateException("process stopped after commit")).when(wake).wakeAfterCommit(runId);
        assertEquals(ACCEPTED, deliver("retry", true).result());
        assertEquals(DUPLICATE, deliver("retry", true).result());
        assertEquals(1, exchanges.findByExecutionIdOrderBySequenceNo(gateId).size());
        assertEquals(1, exchanges.findByExecutionIdOrderBySequenceNo(gateId).getFirst().getDuplicateCount());
        verify(wake).wakeAfterCommit(runId);
        var work = queue.findDispatchable(worker.identity(), runId).orElseThrow().fence();
        resolver.apply(work);
        resolver.apply(work);
        assertEquals(ExternalGateExecutionStatus.RESOLVED, executions.findById(gateId).orElseThrow().getStatus());
        assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals("done", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'", Long.class, runId));
    }

    @Test void retentionPreservesTerminalReferenceBeforeClaimAndDuringEvidence() {
        properties.setMaxExchanges(2);
        journal.appendExchange(outbound(gateId));
        assertEquals(ACCEPTED, deliver("terminal", true).result());
        var terminal = exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "terminal").orElseThrow();
        for (int i = 0; i < 5; i++) journal.appendExchange(outbound(gateId));
        assertTrue(exchanges.findById(terminal.getId()).isPresent());
        assertEquals(terminal.getId(), executions.findById(gateId).orElseThrow().getTerminalExchangeId());
        // A replaced owner may find an accepted observation already claimed, before evidence preparation.
        jdbcTemplate.update("UPDATE external_gate_execution SET status='RESOLVING' WHERE id=?", gateId);
        for (int i = 0; i < 5; i++) journal.appendExchange(outbound(gateId));
        assertTrue(exchanges.findById(terminal.getId()).isPresent());
        resolver.apply(queue.findDispatchable(worker.identity(), runId).orElseThrow().fence());
        assertEquals(ExternalGateExecutionStatus.RESOLVED, executions.findById(gateId).orElseThrow().getStatus());
        assertEquals(terminal.getId(), executions.findById(gateId).orElseThrow().getTerminalExchangeId());
        assertEquals(3, exchanges.findByExecutionIdOrderBySequenceNo(gateId).size());
    }

    @Test void lockedGateDoesNotBlockAnotherGateAndDeadlineIsRecheckedAfterWaiting() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondGate = newGate("other");
        try (var pool = Executors.newFixedThreadPool(3)) {
            var holder = pool.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                var current = executions.findByIdForUpdate(gateId).orElseThrow();
                locked.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new RuntimeException(e); }
                current.setDeadlineAt(Instant.now().minusSeconds(1));
                return executions.save(current);
            }));
            assertTrue(locked.await(10, TimeUnit.SECONDS));
            var waiting = pool.submit(() -> deliver("late", true));
            pool.submit(() -> journal.appendExchange(outbound(secondGate.gateId()))).get(5, TimeUnit.SECONDS);
            assertFalse(waiting.isDone());
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            var error = assertThrows(ExecutionException.class, () -> waiting.get(10, TimeUnit.SECONDS));
            assertEquals(410, ((ExternalGateCallbackService.CallbackRejectedException) error.getCause()).status());
        } finally { release.countDown(); }
        assertTrue(callbackRows.findByExecutionIdAndDedupeKey(gateId, "late").isEmpty());
        assertTrue(ownedCallbacks.findResult(gateId).isEmpty());
        assertEquals("LATE", exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "late").orElseThrow().getObservation());
        verifyNoInteractions(wake);
    }

    @Test void acceptedResultSurvivesDeadlineAndAppliesOnce() {
        assertEquals(ACCEPTED, deliver("before-deadline", true).result());
        var exchange = exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "before-deadline").orElseThrow();
        jdbcTemplate.update("update external_gate_execution set deadline_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), gateId);
        var work = queue.findDispatchable(worker.identity(), runId).orElseThrow().fence();
        resolver.apply(work);
        resolver.apply(work);
        assertEquals(ExternalGateExecutionStatus.RESOLVED, executions.findById(gateId).orElseThrow().getStatus());
        assertEquals(exchange.getId(), executions.findById(gateId).orElseThrow().getTerminalExchangeId());
        assertEquals("done", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'", Long.class, runId));
    }

    private ExternalGateCallbackService.Accepted deliver(String event, boolean generic) {
        return generic ? callbacks.acceptGeneric(runId, gateId, token, event, "success", Map.of("tests", 5),
                "{\"status\":\"success\"}") : callbacks.accept("jenkins", token, event,
                "{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}");
    }

    private ExternalGateExchangeJournal.AppendExchangeRequest outbound(UUID id) {
        return new ExternalGateExchangeJournal.AppendExchangeRequest(id, ExternalGateExchangeDirection.OUTBOUND,
                "TRIGGER", null, "POST", "https://example.test", Map.of(), null, 200, Map.of(), null,
                "ACCEPTED", null, 1L);
    }

    private record GateFixture(UUID runId, UUID gateId) {}
}

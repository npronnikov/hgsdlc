package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.externalgate.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class ExternalGateJournalPostgresTest extends RuntimeIntegrationTestBase {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }
    @Autowired ExternalGateCallbackService callbacks;
    @Autowired ExternalGateTxService tx;
    @Autowired ExternalGateExecutionRepository executions;
    @Autowired RunExternalGateBindingRepository bindings;
    @Autowired ExternalAdapterConfigRepository adapters;
    @Autowired ExternalGateCallbackRepository callbackRows;
    @Autowired ExternalGateProperties properties;
    @Autowired PlatformTransactionManager transactionManager;
    @SpyBean ExternalGateExchangeRepository exchanges;
    @MockBean ExternalGateResolutionService resolution;
    private UUID runId;
    private UUID gateId;
    private UUID bindingId;
    private String token;

    @BeforeEach void setupGate() {
        jdbcTemplate.execute("TRUNCATE flows, runs, external_adapter_config CASCADE");
        resetRuntimeData();
        properties.setMaxExchanges(100);
        var project = createProject("https://example.test/repo.git");
        var now = Instant.now();
        runId = runRepository.save(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("gate@test").flowSnapshotJson("{}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).publishMode(RunPublishMode.LOCAL)
                .status(RunStatus.WAITING_EXTERNAL_GATE).currentNodeId("gate").featureRequest("test")
                .createdBy("test").createdAt(now).gateMode(RunGateMode.REQUIRE_ALL_GATES).build()).getId();
        var issued = new ExternalGateCallbackTokenService().issue();
        token = "Bearer " + issued.plaintext();
        String yaml = "connection:\n  baseUrl: https://jenkins.example.test\n  username: test\njob:\n  path: test\n";
        adapters.save(ExternalAdapterConfigEntity.builder().id("jenkins@race").projectId(project.getId())
                .providerType("jenkins").displayName("Race").status(ExternalAdapterStatus.ACTIVE)
                .completionMode(ExternalGateCompletionMode.CALLBACK).callbackTokenHash(issued.hash()).callbackTokenIssuedAt(now)
                .configYaml(yaml).configSha256("x").secretRef("unused").createdAt(now).updatedAt(now).build());
        bindingId = bindings.save(RunExternalGateBindingEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("gate").adapterId("jenkins@race").configYaml(yaml).configSha256("x")
                .bindingSource("AUTO_SINGLE").boundAt(now).build()).getId();
        gateId = newGate();
    }

    private UUID newGate() {
        return executions.save(ExternalGateExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("gate").bindingId(bindingId).adapterId("jenkins@race")
                .providerType("jenkins").completionMode(ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING).deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now()).build()).getId();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void concurrentDuplicateCallbacksHaveOneEventAndOneResolutionClaim(boolean generic) throws Exception {
        var claims = new AtomicInteger();
        doAnswer(call -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            if (tx.claimForTerminal(call.getArgument(0), call.getArgument(3)).isPresent()) claims.incrementAndGet();
            return null;
        }).when(resolution).resolveTerminal(any(), any(), any(), any());
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Object> delivery = () -> { start.await(10, TimeUnit.SECONDS); return deliver("same", generic); };
            var a = pool.submit(delivery);
            var b = pool.submit(delivery);
            a.get(15, TimeUnit.SECONDS);
            b.get(15, TimeUnit.SECONDS);
        }
        var journal = exchanges.findByExecutionIdOrderBySequenceNo(gateId);
        assertEquals(1, journal.size());
        assertEquals(1, journal.getFirst().getDuplicateCount());
        assertEquals(1, claims.get());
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
                    else tx.appendExchange(outbound(gateId));
                    return null;
                }));
            }
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        }
        var journal = exchanges.findByExecutionIdOrderBySequenceNo(gateId);
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 12).boxed().toList(),
                journal.stream().map(ExternalGateExchangeEntity::getSequenceNo).toList());
        verify(resolution, times(6)).resolveTerminal(eq(gateId), any(), any(), any());
    }

    @Test void journalFailureRollsBackGenericCallbackAndRetryCanResolve() {
        doThrow(new IllegalStateException("injected exchange failure")).when(exchanges).save(any());
        assertThrows(org.springframework.dao.InvalidDataAccessApiUsageException.class, () -> deliver("failed-write", true));
        assertTrue(callbackRows.findByExecutionIdAndDedupeKey(gateId, "failed-write").isEmpty());
        verifyNoInteractions(resolution);
        doCallRealMethod().when(exchanges).save(any());
        deliver("failed-write", true);
        verify(resolution).resolveTerminal(eq(gateId), any(), any(), any());
    }

    @Test void replayAfterJournalCommitCanResolveWithoutInsertingAgain() {
        doThrow(new IllegalStateException("process stopped after commit")).doNothing()
                .when(resolution).resolveTerminal(any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> deliver("retry", true));
        deliver("retry", true);
        assertEquals(1, exchanges.findByExecutionIdOrderBySequenceNo(gateId).size());
        verify(resolution, times(2)).resolveTerminal(eq(gateId), any(), any(), any());
    }

    @Test void retentionPreservesTerminalReferenceBeforeClaimAndDuringEvidence() {
        properties.setMaxExchanges(2);
        tx.appendExchange(outbound(gateId));
        deliver("terminal", true);
        var terminal = exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "terminal").orElseThrow();
        for (int i = 0; i < 5; i++) tx.appendExchange(outbound(gateId));
        assertTrue(exchanges.findById(terminal.getId()).isPresent());
        assertTrue(tx.claimForTerminal(gateId, terminal.getId()).isPresent());
        for (int i = 0; i < 5; i++) tx.appendExchange(outbound(gateId));
        tx.completeResolved(gateId, "on_success", "{}", terminal.getId());
        assertEquals(terminal.getId(), executions.findById(gateId).orElseThrow().getTerminalExchangeId());
        assertEquals(3, exchanges.findByExecutionIdOrderBySequenceNo(gateId).size());
    }

    @Test void lockedGateDoesNotBlockAnotherGateAndDeadlineIsRecheckedAfterWaiting() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondGate = newGate();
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
            pool.submit(() -> tx.appendExchange(outbound(secondGate))).get(5, TimeUnit.SECONDS);
            assertFalse(waiting.isDone());
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            var error = assertThrows(ExecutionException.class, () -> waiting.get(10, TimeUnit.SECONDS));
            assertEquals(410, ((ExternalGateCallbackService.CallbackRejectedException) error.getCause()).status());
        } finally { release.countDown(); }
        assertTrue(callbackRows.findByExecutionIdAndDedupeKey(gateId, "late").isEmpty());
        assertTrue(tx.claimForTerminal(gateId, null).isEmpty());
        verifyNoInteractions(resolution);
    }

    @Test void deadlineBetweenJournalAndClaimPreventsTerminalResult() {
        deliver("before-deadline", true);
        var exchange = exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "before-deadline").orElseThrow();
        jdbcTemplate.update("update external_gate_execution set deadline_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), gateId);
        assertTrue(tx.claimForTerminal(gateId, exchange.getId()).isEmpty());
        assertEquals(ExternalGateExecutionStatus.WAITING, executions.findById(gateId).orElseThrow().getStatus());
    }

    private Object deliver(String event, boolean generic) {
        return generic ? callbacks.acceptGeneric(runId, gateId, token, event, "success", Map.of("tests", 5),
                "{\"status\":\"success\"}") : callbacks.accept("jenkins", token, event,
                "{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}");
    }

    private ExternalGateExchangeJournal.AppendExchangeRequest outbound(UUID id) {
        return new ExternalGateExchangeJournal.AppendExchangeRequest(id, ExternalGateExchangeDirection.OUTBOUND,
                "TRIGGER", null, "POST", "https://example.test", Map.of(), null, 200, Map.of(), null,
                "ACCEPTED", null, 1L);
    }
}

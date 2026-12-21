package ru.hgd.sdlc.useractivity;

import java.net.URI;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import org.springframework.context.ApplicationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationTrace;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Системные события доходят до журнала тем же путём, что и в бою: событие аудита запуска
 * сохраняется через порт хранилища — и его отражение появляется в {@code user_activity_events}.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class SystemEventsIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private ApplicationContext context;
    @Autowired
    private OwnedRunCreationRepository ownedRuns;
    @Autowired
    private AuditTxService auditTxService;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RunNodeTransitionTxService runNodeTransitionTxService;
    @Autowired
    private NodeExecutionTxService nodeExecutionTxService;
    @Autowired
    private ExecutionRunRepository runRepository;
    @Autowired
    private PublishPipelineTxService publishPipelineTxService;
    @Autowired
    private RunRecoveryTxService recoveryTxService;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private ObjectMapper objectMapper;

    private UUID runId;

    @BeforeEach
    void prepare() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        runId = UUID.randomUUID();
        // системное событие рождается вне запроса: в нити теста не должно остаться чужого запроса
        RequestContextHolder.resetRequestAttributes();
    }

    @AfterEach
    void removeAuditRow() {
        jdbcTemplate.update("DELETE FROM audit_events WHERE run_id = ?", runId);
    }

    /** На этой схеме запуск принадлежит зарегистрированному исполнителю: фиксация идёт через владельца. */
    private RunEntity saveRun(RunEntity run) {
        var worker = context.getBeanProvider(WorkerRegistrationSession.class).getIfAvailable();
        String ownerId;
        String workspaceRoot;
        if (worker != null) {
            ownerId = worker.identity().workerId();
            workspaceRoot = worker.workspaceRoot();
        } else {
            ownerId = "journal-fixture-" + UUID.randomUUID();
            var registry = context.getBean(WorkerRegistryRepository.class);
            registry.insertStarting(new WorkerRegistryRepository.Registration(
                    new WorkerRegistryRepository.Identity(ownerId, UUID.randomUUID()),
                    URI.create("http://localhost:8080/internal"), System.getProperty("java.io.tmpdir"), "local", 1));
            workspaceRoot = System.getProperty("java.io.tmpdir");
        }
        run.setWorkspaceRoot(RunWorkspaceRoot.resolve(workspaceRoot, run.getId()).toString());
        String owner = ownerId;
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> ownedRuns.insertRun(run, owner));
        return run;
    }

    @Test
    void runAuditEventSavedThroughThePortReachesTheActivityJournal() throws Exception {
        auditTxService.appendAudit(runId, null, null, "publish_failed", ActorType.SYSTEM, "runtime",
                Map.of("step", "push", "error_code", "E_PUSH", "error_message", "host unreachable",
                        "stdout", "MUST NOT LEAK"));

        UserActivityEventEntity event = awaitSystemEvent("publication.failed");
        assertThat(event.getEventType()).isEqualTo(UserActivityType.PUBLICATION_EVENT);
        assertThat(event.getUserId()).isEqualTo("system");
        assertThat(event.getOnBehalfOf()).isEqualTo("system");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(runId.toString());
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getErrorCode()).isEqualTo("E_PUSH");
        assertThat(event.getErrorMessage()).isEqualTo("host unreachable");
        assertThat(event.getSourceNode()).isNotBlank();
        assertThat(event.getDetailsJson()).contains("\"step\":\"push\"").doesNotContain("MUST NOT LEAK");
        // у системного события нет ни запроса, ни сессии
        assertThat(event.getIp()).isNull();
        assertThat(event.getSessionId()).isNull();
    }

    @Test
    void auditEventsOutsideTheSelectionAreNotMirrored() throws Exception {
        auditTxService.appendAudit(runId, null, null, "node_log", ActorType.SYSTEM, "runtime",
                Map.of("line", "compiled 42 files"));

        Thread.sleep(TimeUnit.MILLISECONDS.toMillis(600));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_activity_events WHERE event_type IN ('RUN_EVENT','GATE_EVENT','AGENT_EVENT','PUBLICATION_EVENT')",
                Long.class)).isZero();
    }

    @Test
    void runThatFailsWithoutAnErrorCodeOfItsOwnKeepsTheGivenReasonOnItsFailureEvent() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        saveRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@failure-handler").flowSnapshotJson("{}").status(RunStatus.RUNNING)
                .currentNodeId("build").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build());
        var execution = nodeExecutionTxService.createNodeExecution(runId, "build", "command", 1);

        // запуск завершается отказом, причины которого в самой строке запуска нет: её даёт переход
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                runNodeTransitionTxService.completeRun(runId, execution.getId(), "done", RunStatus.FAILED,
                        "COMMAND_EXECUTION_FAILED", "exit code 1"));

        UserActivityEventEntity failure = awaitSystemEvent("RUN_EVENT", "run.failed", null);
        assertThat(failure.getResult().name()).isEqualTo("FAILURE");
        assertThat(failure.getErrorCode()).isEqualTo("COMMAND_EXECUTION_FAILED");
        assertThat(failure.getErrorMessage()).isEqualTo("exit code 1");

        UserActivityEventEntity failed = awaitSystemEvent("RUN_EVENT", "run.failed", "exit code 1");
        assertThat(failed.getResult().name()).isEqualTo("FAILURE");
        assertThat(failed.getErrorCode()).isEqualTo("COMMAND_EXECUTION_FAILED");
        assertThat(failed.getErrorMessage()).isEqualTo("exit code 1");
    }

    @Test
    void systemEventWrittenOnARequestThreadDoesNotTakeTheSessionOfTheHuman() throws Exception {
        // как при согласовании гейта: следы решения платформы пишутся в потоке запроса человека
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/runtime/gates/approve");
        UUID session = UUID.randomUUID();
        AuthenticationTrace.mark(request, AuthenticationTrace.SESSION, session);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            auditTxService.appendAudit(runId, null, null, "run_started", ActorType.SYSTEM, "runtime", Map.of());
            auditTxService.appendAudit(runId, null, null, "run_cancelled", ActorType.HUMAN, "alice",
                    Map.of("from_status", "running"));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        UserActivityEventEntity system = awaitSystemEvent("RUN_EVENT", "run.started", null);
        assertThat(system.getUserId()).isEqualTo("system");
        assertThat(system.getSessionId()).isNull();
        assertThat(system.getAuthMethod()).isNull();
        // запрос, из-за которого платформа действовала, остаётся опорой для расследования
        assertThat(system.getHttpMethod()).isEqualTo("POST");
        assertThat(system.getRequestId()).isNotBlank();

        // действие самого человека по-прежнему относится к его сессии
        UserActivityEventEntity human = awaitSystemEvent("RUN_EVENT", "run.cancelled", null);
        assertThat(human.getUserId()).isEqualTo("alice");
        assertThat(human.getSessionId()).isEqualTo(session.toString());
        assertThat(human.getAuthMethod()).isEqualTo("session");
    }

    @Test
    void cancellationOfARunningNodeIsJournaledWithTheNodeAndTheActor() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        saveRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@cancelled-node").flowSnapshotJson("{}").status(RunStatus.RUNNING)
                .currentNodeId("build").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build());
        nodeExecutionTxService.createNodeExecution(runId, "build", "command", 1);

        recoveryTxService.cancelRun(runId, "alice");

        UserActivityEventEntity node = awaitSystemEvent("RUN_EVENT", "run.node_cancelled", "build");
        assertThat(node.getUserId()).isEqualTo("alice");
        assertThat(node.getDetailsJson()).contains("\"node_id\":\"build\"").contains("\"node_kind\":\"command\"");
        UserActivityEventEntity run = awaitSystemEvent("RUN_EVENT", "run.cancelled", null);
        assertThat(run.getUserId()).isEqualTo("alice");
    }

    @Test
    void commentOfTheStopRequestReachesTheCancellationEvent() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        saveRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@stop-comment").flowSnapshotJson("{}").status(RunStatus.STOPPING)
                .currentNodeId("build").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build());
        // запрос остановки пришёл от человека: комментарий остался в событии аудита этого запроса
        auditTxService.appendAudit(runId, null, null, AuditEvent.RUN_STOP_REQUESTED, ActorType.HUMAN, "alice",
                Map.of("from_status", "running", "comment", "wrong branch, password=hunter2"));

        // остановку завершает нить исполнителя — комментария у неё нет, она берёт его из события запроса
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                recoveryTxService.completeOwnedStop(runRepository.findById(runId).orElseThrow(), "worker-1"));

        UserActivityEventEntity cancelled = awaitSystemEvent("RUN_EVENT", "run.cancelled", null);
        assertThat(cancelled.getDetailsJson()).contains("\"from_status\":\"stopping\"")
                .contains("\"comment\":\"wrong branch, [REDACTED:password]\"");
    }

    @Test
    void gateTimeoutAndTheRunFailureItCausesCarryTheReasonOfTheTimeout() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@gate-timeout").flowSnapshotJson("{}").status(RunStatus.RUNNING)
                .currentNodeId("build").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build();
        saveRun(run);
        var gate = nodeExecutionTxService.createNodeExecution(runId, "build", "external_gate", 1);
        auditTxService.appendAudit(runId, gate.getId(), null, "external_gate_timed_out", ActorType.SYSTEM, "runtime",
                Map.of("external_gate_id", "e1", "deadline_at", Instant.now().toString(),
                        "error_code", "EXTERNAL_GATE_DEADLINE",
                        "error_message", "External gate did not complete before deadline"));
        var terminal = nodeExecutionTxService.createNodeExecution(runId, "done", "terminal", 1);
        // маршрут on_timeout завершает запуск отказом; причина берётся из события таймаута внешнего гейта
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                runNodeTransitionTxService.completeRun(runId, terminal.getId(), "done", RunStatus.FAILED,
                        "EXTERNAL_GATE_DEADLINE", "External gate did not complete before deadline"));

        UserActivityEventEntity timedOut = awaitSystemEvent("GATE_EVENT", "gate.external_timed_out", null);
        assertThat(timedOut.getResult().name()).isEqualTo("FAILURE");
        assertThat(timedOut.getErrorCode()).isEqualTo("EXTERNAL_GATE_DEADLINE");
        assertThat(timedOut.getErrorMessage()).isEqualTo("External gate did not complete before deadline");

        // маршрут on_timeout не оставляет запуску своего кода ошибки: у события отказа причина таймаута
        UserActivityEventEntity failed = awaitSystemEvent("RUN_EVENT", "run.failed", null);
        assertThat(failed.getResult().name()).isEqualTo("FAILURE");
        assertThat(failed.getErrorCode()).isEqualTo("EXTERNAL_GATE_DEADLINE");
        assertThat(failed.getErrorMessage()).isEqualTo("External gate did not complete before deadline");
    }

    @Test
    void rejectedPullRequestGroupCarriesTheReasonOfTheRejection() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        saveRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@pr-rejected").flowSnapshotJson("{}").status(RunStatus.AWAITING_MERGE)
                .currentNodeId("done").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build());

        publishPipelineTxService.markPublishPrRejected(runId, List.of("api", "web"), 3);

        UserActivityEventEntity rejected = awaitSystemEvent("publication.pr_group_rejected");
        assertThat(rejected.getResult().name()).isEqualTo("FAILURE");
        assertThat(rejected.getErrorCode()).isEqualTo("PR_CLOSED_WITHOUT_MERGE");
        assertThat(rejected.getErrorMessage()).isEqualTo("Pull request closed without merge: api, web");
        // отклонённые репозитории — список имён, а не строка с разделителями
        assertThat(objectMapper.readTree(rejected.getDetailsJson()).path("rejected_repositories")
                .toString()).isEqualTo("[\"api\",\"web\"]");
    }

    @Test
    void agentInvocationEventsNameTheAgentAndTheNode() throws Exception {
        auditTxService.appendAudit(runId, null, null, "agent_invocation_started", ActorType.SYSTEM, "runtime",
                Map.of("node_id", "ai-draft", "coding_agent", "claude", "turn_no", 2));
        auditTxService.appendAudit(runId, null, null, "agent_session_selected", ActorType.SYSTEM, "runtime",
                Map.of("node_id", "ai-draft", "coding_agent", "claude", "effective_model", "m"));

        UserActivityEventEntity started = awaitSystemEvent("AGENT_EVENT", "agent.invocation_started", "ai-draft");
        assertThat(started.getUserId()).isEqualTo("system");
        assertThat(started.getOnBehalfOf()).isEqualTo("agent:claude");
        assertThat(started.getDetailsJson()).contains("\"coding_agent\":\"claude\"");
        UserActivityEventEntity selected = awaitSystemEvent("AGENT_EVENT", "agent.session_selected", "ai-draft");
        assertThat(selected.getOnBehalfOf()).isEqualTo("agent:claude");
    }

    @Test
    void publicationStepsReachTheJournalWithTheirRepositoryAndWithoutAFalseCommit() throws Exception {
        UUID projectId = UUID.randomUUID();
        runId = UUID.randomUUID();
        saveRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@publish-steps").flowSnapshotJson("{}").status(RunStatus.WAITING_PUBLISH)
                .currentNodeId("done").featureRequest("test").createdBy("tester").createdAt(Instant.now()).build());

        publishPipelineTxService.markPublishCommitSkipped(runId, "nothing_to_commit");
        publishPipelineTxService.markPublishPushSucceeded(runId, List.of("main", "docs"));
        publishPipelineTxService.markPublishPrSucceeded(runId, "docs", "https://git.example/merge_requests/7", 7);

        UserActivityEventEntity skipped = awaitSystemEvent("publication.commit_skipped");
        assertThat(skipped.getResult().name()).isEqualTo("SUCCESS");
        assertThat(skipped.getDetailsJson()).contains("\"reason\":\"nothing_to_commit\"");
        UserActivityEventEntity pushed = awaitSystemEvent("publication.push_succeeded");
        assertThat(pushed.getDetailsJson()).contains("\"repositories\":[\"main\",\"docs\"]");
        UserActivityEventEntity pr = awaitSystemEvent("publication.pr_succeeded");
        assertThat(pr.getDetailsJson()).contains("\"repository_alias\":\"docs\"");
    }

    @Test
    void missingTokenAccountingIsMirroredAsAnAgentEvent() throws Exception {
        auditTxService.appendAudit(runId, null, null, "token_usage_unavailable", ActorType.SYSTEM, "runtime",
                Map.of("node_id", "ai-create-files", "coding_agent", "claude", "turn_no", 1, "source", "unavailable",
                        "warnings", List.of("Claude token usage not found")));

        UserActivityEventEntity event = awaitSystemEvent("AGENT_EVENT", "agent.token_usage_unavailable", null);
        assertThat(event.getDetailsJson()).contains("\"coding_agent\":\"claude\"").contains("\"source\":\"unavailable\"");
        assertThat(event.getOnBehalfOf()).isEqualTo("system");
    }

    private UserActivityEventEntity awaitSystemEvent(String action) throws InterruptedException {
        return awaitSystemEvent("PUBLICATION_EVENT", action, null);
    }

    /** Ждёт событие, в деталях или тексте ошибки которого есть отличительная строка. */
    private UserActivityEventEntity awaitSystemEvent(String type, String action, String marker)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> events = activityRepository.findEvents(
                    new UserActivityRepository.UserActivityEventFilter(null, List.of(type), null, null,
                            null, null, null, null, null, null, null), 50);
            for (UserActivityEventEntity event : events) {
                boolean marked = marker == null
                        || String.valueOf(event.getDetailsJson()).contains(marker)
                        || String.valueOf(event.getErrorMessage()).contains(marker);
                if (action.equals(event.getAction()) && marked) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no system event " + action + " within " + AWAIT_TIMEOUT_SECONDS + "s");
    }
}

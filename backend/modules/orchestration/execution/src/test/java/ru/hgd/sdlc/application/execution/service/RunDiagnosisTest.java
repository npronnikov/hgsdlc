package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.execution.result.RunDiagnosis;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RunDiagnosisTest {
    private static final String CODE = "COMMAND_EXECUTION_FAILED";

    private static RunDiagnosis from(RunView run, List<NodeView> nodes, List<AuditView> events,
                                    List<String> retryCodes) {
        return RunDiagnosis.resolve(run, nodes, (id, type) -> events.stream()
                .filter(e -> Objects.equals(e.runId(), run.id()) && (id == null || Objects.equals(e.nodeExecutionId(), id)))
                .filter(e -> type.equals(e.eventType()))
                .max(Comparator.comparingLong(AuditView::sequenceNo)).orElse(null), retryCodes, true);
    }

    private NodeView attempt(String kind, NodeExecutionStatus status, long time) {
        var node = mock(NodeView.class);
        when(node.id()).thenReturn(UUID.randomUUID());
        when(node.nodeKind()).thenReturn(kind);
        when(node.nodeId()).thenReturn(kind);
        when(node.currentLine()).thenReturn(true);
        when(node.status()).thenReturn(status);
        when(node.startedAt()).thenReturn(Instant.ofEpochSecond(time));
        when(node.errorCode()).thenReturn(CODE);
        when(node.preAttemptSha()).thenReturn("abc");
        when(node.checkpointRef()).thenReturn("checkpoint");
        return node;
    }

    @Test
    void failureTransitionSelectsCommandAndOnlyItsSafeAuditFields() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("terminal");
        when(run.errorCode()).thenReturn(CODE);
        var command = attempt("command", NodeExecutionStatus.FAILED, 1);
        var terminal = attempt("terminal", NodeExecutionStatus.FAILED, 2);
        var audit = new AuditView(UUID.randomUUID(), run.id(), command.id(), null, 2L,
                "node_execution_failed", Instant.now(), null, null,
                "{\"stderr\":\"password=private\",\"instruction\":\"internal\"}");
        var result = from(run, List.of(terminal, command), List.of(audit), List.of(CODE));
        assertThat(result.execution()).isEqualTo(command.id());
        assertThat(result.evidence()).contains("stderr").doesNotContain("private", "internal");
        assertThat(result.retryable()).isTrue();
        when(run.clearedAt()).thenReturn(Instant.now());
        assertThat(from(run, List.of(command), List.of(), List.of(CODE)).retryable()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "FAILED, COMMAND_EXECUTION_FAILED, command, Expected length 2 received 12",
            "FAILED, MISSING_EXECUTION_CONTEXT, ai, implement/export-schema.json",
            "FAILED, AGENT_SESSION_RESUME_FAILED, ai, Previous session missing",
            "CRASHED, RUNTIME_CRASHED, ai, worker_restart_reconciliation",
            "FAILED, WORKSPACE_PREPARATION_FAILED, platform, No space left on device",
            "PUBLISH_FAILED, PUBLISH_REMOTE_CHANGED, platform, Branch moved",
            "PUBLISH_FAILED, PR_CLOSED_WITHOUT_MERGE, platform, Closed without merge",
            "FAILED, UNKNOWN, platform, No additional information"
    })
    void selectsEvidenceFromTheFailingStage(RunStatus status, String code, String source, String message) {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(status);
        when(run.perAttemptCheckpoints()).thenReturn(true);
        when(run.errorCode()).thenReturn(code);
        when(run.currentNodeId()).thenReturn(source);
        when(run.errorMessage()).thenReturn(message);
        var previous = attempt("command", NodeExecutionStatus.FAILED, 1);
        when(previous.currentLine()).thenReturn(false);
        var failed = attempt(source, status == RunStatus.CRASHED ? NodeExecutionStatus.CRASHED : NodeExecutionStatus.FAILED, 2);
        when(failed.errorCode()).thenReturn(code);
        boolean platform = "platform".equals(source);
        var result = from(run, platform ? List.of(previous) : List.of(previous, failed),
                List.of(), List.of(CODE));
        assertThat(result.execution()).isEqualTo(platform ? null : failed.id());
        assertThat(result.code()).isEqualTo(code);
        assertThat(result.message()).isEqualTo(message);
        assertThat(result.recoverable()).isEqualTo(status == RunStatus.CRASHED);
        assertThat(result.retryable()).isEqualTo(code.equals(CODE));
    }

    @Test
    void terminalUsesTransitionInsteadOfAttemptNumbersAcrossNodes() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("terminal");
        when(run.errorCode()).thenReturn(CODE);
        var previous = attempt("ai", NodeExecutionStatus.SUCCEEDED, 1);
        when(previous.attemptNo()).thenReturn(4);
        var failed = attempt("command", NodeExecutionStatus.FAILED, 1);
        var nodes = List.of(previous, failed, attempt("terminal", NodeExecutionStatus.FAILED, 2));
        assertThat(from(run, nodes, List.of(), List.of(CODE)).execution()).isEqualTo(failed.id());
        var edge = new AuditView(UUID.randomUUID(), run.id(), previous.id(), null, 2, "transition_applied",
                Instant.now(), null, null, "{\"target_node_id\":\"terminal\"}");
        assertThat(from(run, nodes, List.of(edge), List.of(CODE)).execution()).isNull();
    }

    @Test
    void onlyOffersRetryWhenTheOwnerWouldRestoreTheDiagnosedAttempt() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("fail");
        when(run.errorCode()).thenReturn(CODE);
        when(run.perAttemptCheckpoints()).thenReturn(true);
        when(run.flowSnapshotJson()).thenReturn("""
                {"nodes":[{"id":"fail","type":"terminal"}]}
                """);
        var command = attempt("command", NodeExecutionStatus.FAILED, 1);
        var other = attempt("ai", NodeExecutionStatus.FAILED, 2);
        var terminal = attempt("terminal", NodeExecutionStatus.SUCCEEDED, 3);
        when(terminal.nodeId()).thenReturn("fail");
        var edge = new AuditView(UUID.randomUUID(), run.id(), command.id(), null, 2, "transition_applied",
                Instant.now(), null, null, "{\"target_node_id\":\"fail\"}");
        var nodes = List.of(command, other, terminal);
        var result = from(run, nodes, List.of(edge), List.of(CODE));
        assertThat(result.execution()).isEqualTo(command.id());
        assertThat(result.retryable()).isFalse();
        when(other.currentLine()).thenReturn(false);
        assertThat(from(run, nodes, List.of(edge), List.of(CODE)).retryable()).isTrue();
        when(run.perAttemptCheckpoints()).thenReturn(false);
        assertThat(from(run, nodes, List.of(edge), List.of(CODE)).retryable()).isFalse();
    }

    @Test
    void timeoutEvidenceIsBoundToCurrentTransitionAndCannotRetrySuccessfulNode() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("terminal");
        var gate = attempt("external_gate", NodeExecutionStatus.SUCCEEDED, 1);
        var nodes = List.of(gate, attempt("terminal", NodeExecutionStatus.FAILED, 2));
        var edge = new AuditView(UUID.randomUUID(), run.id(), gate.id(), null, 1, "transition_applied",
                Instant.now(), null, null, "{\"target_node_id\":\"terminal\",\"transition\":\"on_timeout\"}");
        var timeout = new AuditView(UUID.randomUUID(), run.id(), gate.id(), null, 2, "external_gate_timed_out",
                Instant.now(), null, null, "{\"deadline_at\":\"2026-01-02T00:00:00Z\"}");
        var result = from(run, nodes, List.of(edge, timeout), List.of(CODE));
        assertThat(result.execution()).isEqualTo(gate.id());
        assertThat(result.event()).isEqualTo("external_gate_timed_out");
        assertThat(result.evidence()).contains("deadline_at");
        assertThat(result.retryable()).isFalse();
        assertThat(from(run, nodes, List.of(timeout), List.of(CODE)).event()).isNull();
    }

    @Test
    void successfulRetrySupersedesEarlierFailure() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.errorCode()).thenReturn(CODE);
        when(run.currentNodeId()).thenReturn("command");
        var old = attempt("command", NodeExecutionStatus.FAILED, 1);
        var retry = attempt("command", NodeExecutionStatus.SUCCEEDED, 2);
        assertThat(from(run, List.of(retry, old), List.of(), List.of(CODE)).execution()).isNull();
        when(run.status()).thenReturn(RunStatus.PUBLISH_FAILED);
        assertThat(from(run, List.of(old), List.of(), List.of(CODE)).execution()).isNull();
    }

    @Test
    void excludesProtectedOrUnrestorableAttemptsAndUnrelatedEvents() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("ai");
        when(run.errorCode()).thenReturn(CODE);
        var ai = attempt("ai", NodeExecutionStatus.FAILED, 1);
        when(run.benchmarkProtected()).thenReturn(true);
        assertThat(from(run, List.of(ai), List.of(), List.of(CODE)).retryable()).isFalse();
        when(run.benchmarkProtected()).thenReturn(false);
        when(ai.preAttemptSha()).thenReturn(null);
        assertThat(from(run, List.of(ai), List.of(), List.of(CODE)).retryable()).isFalse();
        when(ai.preAttemptSha()).thenReturn("abc");
        when(ai.checkpointRef()).thenReturn(" ");
        when(run.perAttemptCheckpoints()).thenReturn(true);
        assertThat(from(run, List.of(ai), List.of(), List.of(CODE)).retryable()).isFalse();
        when(run.status()).thenReturn(RunStatus.CRASHED);
        when(ai.status()).thenReturn(NodeExecutionStatus.SUCCEEDED);
        assertThat(from(run, List.of(ai), List.of(), List.of(CODE)).execution()).isNull();
        when(run.status()).thenReturn(RunStatus.COMPLETED);
        var old = new AuditView(UUID.randomUUID(), run.id(), null, null, 2, "run_crashed", Instant.now(), null, null, "{}");
        assertThat(from(run, List.of(), List.of(old), List.of(CODE)).event()).isNull();
    }

    @Test
    void summaryRedactionPreservesValidJson() throws Exception {
        var safe = RunDiagnosis.safeSummary("{\"actions\":[\"password=\\\"fake value\\\"\",\"done\"]}");
        assertThat(safe).doesNotContain("fake", "value");
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(safe).path("actions").get(1).asText())
                .isEqualTo("done");
    }

    @Test
    void failedActionRequiresOperateRightsEvenWithMatchingCheckpoint() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.FAILED);
        when(run.currentNodeId()).thenReturn("command");
        when(run.errorCode()).thenReturn(CODE);
        var failed = attempt("command", NodeExecutionStatus.FAILED, 1);
        var result = RunDiagnosis.resolve(run, List.of(failed), (id, type) -> null, List.of(CODE), false);
        assertThat(result.execution()).isEqualTo(failed.id());
        assertThat(result.retryable()).isFalse();
        var permitted = from(run, List.of(failed), List.of(), List.of("command-execution-failed"));
        assertThat(permitted.retryable()).isTrue();
        when(run.debugMode()).thenReturn(true);
        assertThat(from(run, List.of(failed), List.of(), List.of(CODE)).retryable()).isFalse();
    }

    @Test
    void onlyAnInterruptedExecutableRequiresTheOwnersPerAttemptCheckpoint() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.CRASHED);
        when(run.currentNodeId()).thenReturn("ai");
        when(run.errorCode()).thenReturn("RUNTIME_CRASHED");
        var interrupted = attempt("ai", NodeExecutionStatus.CRASHED, 1);
        when(interrupted.errorCode()).thenReturn("RUNTIME_CRASHED");
        var history = List.of(interrupted);
        assertThat(from(run, history, List.of(), List.of()).recoverable()).isFalse();
        when(run.perAttemptCheckpoints()).thenReturn(true);
        assertThat(from(run, history, List.of(), List.of()).recoverable()).isTrue();
        when(interrupted.preAttemptSha()).thenReturn(" ");
        assertThat(from(run, history, List.of(), List.of()).recoverable()).isFalse();
        when(interrupted.status()).thenReturn(NodeExecutionStatus.SUCCEEDED);
        var result = from(run, history, List.of(), List.of());
        assertThat(result.execution()).isNull();
        assertThat(result.recoverable()).isTrue();
        assertThat(RunDiagnosis.resolve(run, history, (id, type) -> null, List.of(), false).recoverable()).isFalse();
    }

    @Test
    void rejectsPreviousCrashAndEvidenceForAnotherAttemptOrRun() {
        var run = mock(RunView.class);
        var runId = UUID.randomUUID();
        when(run.id()).thenReturn(runId);
        when(run.status()).thenReturn(RunStatus.CRASHED);
        when(run.currentNodeId()).thenReturn("ai");
        when(run.finishedAt()).thenReturn(Instant.ofEpochSecond(2));
        var old = new AuditView(UUID.randomUUID(), runId, null, null, 2, "run_crashed",
                Instant.ofEpochSecond(1), null, null, "{\"reason\":\"old\"}");
        var wrong = new AuditView(UUID.randomUUID(), runId, UUID.randomUUID(), null, 3, "run_crashed",
                Instant.ofEpochSecond(2), null, null, "{\"reason\":\"other\"}");
        assertThat(from(run, List.of(), List.of(old), List.of()).event()).isNull();
        assertThat(RunDiagnosis.resolve(run, List.of(), (id, type) -> wrong, List.of(), true).event()).isNull();
        var otherRun = new AuditView(UUID.randomUUID(), UUID.randomUUID(), null, null, 4, "run_crashed",
                Instant.ofEpochSecond(2), null, null, "{\"reason\":\"different run\"}");
        assertThat(RunDiagnosis.resolve(run, List.of(), (id, type) -> otherRun, List.of(), true).event()).isNull();
        var current = new AuditView(UUID.randomUUID(), runId, null, null, 5, "run_crashed",
                Instant.ofEpochSecond(2), null, null, "{\"reason\":\"worker_restart_reconciliation\"}");
        assertThat(from(run, List.of(), List.of(old, current), List.of()).evidence())
                .isEqualTo("reason = worker_restart_reconciliation");
    }

    @Test
    void checksPublishCodeAndPhaseAndOnlyOffersAuthorizedPublication() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.PUBLISH_FAILED);
        when(run.errorCode()).thenReturn("PUBLISH_REMOTE_CHANGED");
        when(run.publishErrorStep()).thenReturn("push");
        var previous = new AuditView(UUID.randomUUID(), run.id(), null, null, 1, "publish_failed",
                Instant.now(), null, null, "{\"step\":\"merge\",\"error_code\":\"PR_CLOSED_WITHOUT_MERGE\"}");
        var result = from(run, List.of(), List.of(previous), List.of());
        assertThat(result.event()).isNull();
        assertThat(result.republishable()).isTrue();
        assertThat(RunDiagnosis.resolve(run, List.of(), (id, type) -> null, List.of(), false).republishable()).isFalse();
        when(run.clearedAt()).thenReturn(Instant.now());
        assertThat(from(run, List.of(), List.of(), List.of()).republishable()).isFalse();
    }

    @Test
    void workspaceSetupFailureAndExcludedRetryCannotResurrectAnOlderCrash() {
        var run = mock(RunView.class);
        when(run.status()).thenReturn(RunStatus.CRASHED);
        when(run.currentNodeId()).thenReturn("command");
        when(run.perAttemptCheckpoints()).thenReturn(true);
        var previous = attempt("command", NodeExecutionStatus.CRASHED, 1);
        var excluded = attempt("command", NodeExecutionStatus.SUCCEEDED, 2);
        when(excluded.currentLine()).thenReturn(false);
        var result = from(run, List.of(previous, excluded), List.of(), List.of());
        assertThat(result.execution()).isNull();
        when(run.errorCode()).thenReturn("WORKSPACE_PREPARATION_FAILED");
        when(previous.errorCode()).thenReturn("WORKSPACE_PREPARATION_FAILED");
        var preparation = from(run, List.of(previous), List.of(), List.of());
        assertThat(preparation.execution()).isNull();
        assertThat(preparation.recoverable()).isFalse();
    }
}

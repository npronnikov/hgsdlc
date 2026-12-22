package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Продолжение ACP-сессии вместо переделывания узла: retry-петля
 * executeNodeTurn при кодах из настроек, резюм через LOAD_SESSION
 * с сохранённым id сессии, backoff 3→30с, лимит попыток.
 */
class AcpSessionResumeTest {

    private AcpRuntimeAdapter adapter(AcpSessionResumeProperties properties) {
        return adapter(properties, mock(AcpProcessManager.class));
    }

    private AcpRuntimeAdapter adapter(AcpSessionResumeProperties properties, AcpProcessManager manager) {
        AcpRuntimeAdapter real = new AcpRuntimeAdapter(
                manager, mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings.class),
                mock(com.fasterxml.jackson.databind.ObjectMapper.class), properties);
        AcpRuntimeAdapter spied = spy(real);
        // спим по-настоящему только там, где проверяем паузы отдельно
        return spied;
    }

    private ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort.NodeTurnRequest request(
            AcpSessionOperation operation, String sessionId) {
        return new ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort.NodeTurnRequest(
                AcpRuntimeSnapshots.run(RunEntity.builder().id(UUID.randomUUID()).build()), null,
                AcpRuntimeSnapshots.attempt(new NodeExecutionEntity()), "claude",
                java.nio.file.Path.of("/tmp/ws"), java.nio.file.Path.of("/tmp/prompt.txt"),
                java.nio.file.Path.of("/tmp/stdout.log"), java.nio.file.Path.of("/tmp/stderr.log"),
                null, null, operation, sessionId, null, null, java.util.List.of(), java.util.List.of(), null
        );
    }

    @SuppressWarnings("unchecked")
    private void stubAttempt(
            AcpRuntimeAdapter spied,
            AtomicReference<String> sessionIdSink,
            Object outcome
    ) {
        doAnswer(invocation -> {
            AtomicReference<String> ref = invocation.getArgument(2);
            if (sessionIdSink.get() != null) {
                ref.set(sessionIdSink.get());
            }
            if (outcome instanceof RuntimeException ex) {
                // сессия успела создаться до сбоя промпта — id фиксируется
                if (sessionIdSink.get() == null) {
                    ref.set("session-created-before-failure");
                    sessionIdSink.set("session-created-before-failure");
                }
                throw ex;
            }
            return outcome;
        }).when(spied).executeNodeTurnOnce(any(), any(), any());
    }

    @Test
    void uncertainCompletionIsNeverReplayedEvenWhenConfiguredAsRetryable() {
        AcpSessionResumeProperties props = new AcpSessionResumeProperties();
        props.setRetryableErrorCodes(java.util.List.of("ACP_COMPLETION_OBSERVATION_LOST"));
        AcpRuntimeAdapter spied = adapter(props);
        doThrow(AcpCompletionBarrier.error("OBSERVATION_LOST", "lost after parent response"))
                .when(spied).executeNodeTurnOnce(any(), any(), any());
        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null)))
                .isInstanceOf(AcpRuntimeException.class);
        verify(spied, times(1)).executeNodeTurnOnce(any(), any(), any());
        verify(spied, org.mockito.Mockito.never()).sleepBeforeRetry(any());
    }

    @Test
    void uncertainStopPreventsRetryOfAnOtherwiseRetryableTurn() {
        var properties = new AcpSessionResumeProperties();
        properties.setRetryableErrorCodes(java.util.List.of("ACP_TIMEOUT"));
        var manager = mock(AcpProcessManager.class);
        var task = mock(WorkerRunProcesses.Task.class);
        when(manager.beginTask()).thenReturn(task);
        var request = request(AcpSessionOperation.NEW_SESSION, null);
        var spied = adapter(properties, manager);
        var bodyFailure = new AcpRuntimeException("ACP_TIMEOUT", "timed out while exit is unconfirmed");
        when(manager.hasUnconfirmedProcesses(request.run().id())).thenReturn(true);
        doThrow(bodyFailure).when(spied).executeNodeTurnOnce(any(), any(), any());

        assertThat(properties.isRetryable(bodyFailure.getErrorCode())).isTrue();
        assertThatThrownBy(() -> spied.executeNodeTurn(request)).isSameAs(bodyFailure);
        verify(spied, times(1)).executeNodeTurnOnce(any(), any(), any());
        verify(spied, org.mockito.Mockito.never()).sleepBeforeRetry(any());
        verify(manager, times(1)).beginTask();
        verify(task, times(1)).close();
    }

    @Test
    void resumesSameSessionOnRetryableErrorAndSucceeds() {
        AcpSessionResumeProperties props = new AcpSessionResumeProperties();
        var manager = mock(AcpProcessManager.class);
        var task = mock(WorkerRunProcesses.Task.class);
        when(manager.beginTask()).thenReturn(task);
        AcpRuntimeAdapter spied = adapter(props, manager);
        doNothing().when(spied).sleepBeforeRetry(any());
        // первая попытка: сессия создана, промпт упал ретраебельным кодом; вторая — успех
        doAnswer(invocation -> {
            ((AtomicReference<String>) invocation.getArgument(2)).set("session-created-before-failure");
            throw new AcpRuntimeException("ACP_REQUEST_FAILED", "agent error");
        }).doAnswer(invocation -> {
            assertThat(((AtomicReference<String>) invocation.getArgument(2)).get()).isEqualTo("session-created-before-failure");
            return new AcpTurnResult("session-created-before-failure", null, "end_turn", "ok");
        }).when(spied).executeNodeTurnOnce(any(), any(), any());

        AcpTurnResult result = spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null));

        assertThat(result.sessionId()).isEqualTo("session-created-before-failure");
        verify(spied, times(2)).executeNodeTurnOnce(any(), any(), any());
        // вторая попытка обязана идти через LOAD_SESSION с сохранённым id
        var captor = org.mockito.ArgumentCaptor.forClass(AcpSessionOperation.class);
        var refCaptor = org.mockito.ArgumentCaptor.forClass(AtomicReference.class);
        verify(spied, times(2)).executeNodeTurnOnce(any(), captor.capture(), refCaptor.capture());
        assertThat(captor.getAllValues()).containsExactly(
                AcpSessionOperation.NEW_SESSION, AcpSessionOperation.LOAD_SESSION);
        verify(spied).sleepBeforeRetry(Duration.ofSeconds(3));
        var ordered = inOrder(manager, spied, task);
        ordered.verify(manager).beginTask();
        ordered.verify(spied).executeNodeTurnOnce(any(), eq(AcpSessionOperation.NEW_SESSION), any());
        ordered.verify(spied).sleepBeforeRetry(Duration.ofSeconds(3));
        ordered.verify(spied).executeNodeTurnOnce(any(), eq(AcpSessionOperation.LOAD_SESSION), any());
        ordered.verify(task).close();
        verify(manager, times(1)).beginTask();
        verify(task, times(1)).close();
    }

    @Test
    void explicitLoadFailureRetriesOnlyTheRequestedSession() {
        var props = new AcpSessionResumeProperties();
        props.setMaxAttempts(2);
        var spied = adapter(props);
        doNothing().when(spied).sleepBeforeRetry(any());
        var failure = new AcpRuntimeException("ACP_REQUEST_FAILED", "load failed");
        doAnswer(call -> {
            assertThat(call.getArgument(1, AcpSessionOperation.class)).isEqualTo(AcpSessionOperation.LOAD_SESSION);
            assertThat(call.getArgument(2, AtomicReference.class).get()).isEqualTo("selected");
            throw failure;
        }).when(spied).executeNodeTurnOnce(any(), any(), any());

        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.LOAD_SESSION, "selected")))
                .isSameAs(failure);
        verify(spied, times(2)).executeNodeTurnOnce(any(), any(), any());
    }

    @Test
    void givesUpAfterMaxAttemptsAndRethrows() {
        AcpSessionResumeProperties props = new AcpSessionResumeProperties();
        props.setMaxAttempts(3);
        AcpRuntimeAdapter spied = adapter(props);
        doNothing().when(spied).sleepBeforeRetry(any());
        doThrow(new AcpRuntimeException("ACP_TIMEOUT", "timeout"))
                .when(spied).executeNodeTurnOnce(any(), any(), any());

        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null)))
                .isInstanceOf(AcpRuntimeException.class)
                .hasMessageContaining("timeout");
        verify(spied, times(3)).executeNodeTurnOnce(any(), any(), any());
        verify(spied, times(2)).sleepBeforeRetry(any());
        verify(spied).sleepBeforeRetry(Duration.ofSeconds(3));
        verify(spied).sleepBeforeRetry(Duration.ofSeconds(6));
    }

    @Test
    void nonRetryableCodeFailsImmediately() {
        var manager = mock(AcpProcessManager.class);
        var task = mock(WorkerRunProcesses.Task.class);
        when(manager.beginTask()).thenReturn(task);
        AcpRuntimeAdapter spied = adapter(new AcpSessionResumeProperties(), manager);
        var bodyFailure = new AcpRuntimeException("ACP_PROCESS_START_FAILED", "spawn");
        doThrow(bodyFailure)
                .when(spied).executeNodeTurnOnce(any(), any(), any());

        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null)))
                .isSameAs(bodyFailure);
        verify(spied, times(1)).executeNodeTurnOnce(any(), any(), any());
        var ordered = inOrder(manager, spied, task);
        ordered.verify(manager).beginTask();
        ordered.verify(spied).executeNodeTurnOnce(any(), any(), any());
        ordered.verify(task).close();
        verify(manager, times(1)).beginTask();
        verify(task, times(1)).close();
    }

    @Test
    void taskCleanupFailurePreventsReturningSuccessfulTurn() {
        var manager = mock(AcpProcessManager.class);
        var task = mock(WorkerRunProcesses.Task.class);
        when(manager.beginTask()).thenReturn(task);
        var spied = adapter(new AcpSessionResumeProperties(), manager);
        var cleanupFailure = new WorkerRunProcesses.TaskCleanupException(new IllegalStateException("exit not confirmed"));
        doThrow(cleanupFailure).when(task).close();
        org.mockito.Mockito.doReturn(new AcpTurnResult("session", null, "end_turn", "ok"))
                .when(spied).executeNodeTurnOnce(any(), any(), any());

        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null)))
                .isInstanceOf(RunWorkerUnavailableException.class)
                .hasCause(cleanupFailure);
        verify(spied, times(1)).executeNodeTurnOnce(any(), any(), any());
        verify(manager, times(1)).beginTask();
        verify(task, times(1)).close();
    }

    @Test
    void taskCleanupFailurePreservesEarlierTurnFailure() {
        var manager = mock(AcpProcessManager.class);
        var task = mock(WorkerRunProcesses.Task.class);
        when(manager.beginTask()).thenReturn(task);
        var spied = adapter(new AcpSessionResumeProperties(), manager);
        var bodyFailure = new AcpRuntimeException("ACP_PROCESS_START_FAILED", "spawn");
        var cleanupFailure = new WorkerRunProcesses.TaskCleanupException(new IllegalStateException("exit not confirmed"));
        doThrow(bodyFailure).when(spied).executeNodeTurnOnce(any(), any(), any());
        doThrow(cleanupFailure).when(task).close();

        assertThatThrownBy(() -> spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null)))
                .isInstanceOf(RunWorkerUnavailableException.class)
                .hasCause(bodyFailure);
        assertThat(bodyFailure.getSuppressed()).containsExactly(cleanupFailure);
        verify(spied, times(1)).executeNodeTurnOnce(any(), any(), any());
        verify(manager, times(1)).beginTask();
        verify(task, times(1)).close();
    }

    @Test
    void keepsOriginalOperationWhenSessionWasNeverCreated() {
        AcpRuntimeAdapter spied = adapter(new AcpSessionResumeProperties());
        doNothing().when(spied).sleepBeforeRetry(any());
        // сессия не создана (сбой на newSession): id остаётся null, повтор — та же операция
        doThrow(new AcpRuntimeException("ACP_TIMEOUT", "timeout"))
                .doThrow(new AcpRuntimeException("ACP_TIMEOUT", "timeout"))
                .doReturn(new AcpTurnResult("finally-created", null, "end_turn", "ok"))
                .when(spied).executeNodeTurnOnce(any(), any(), any());

        AcpTurnResult result = spied.executeNodeTurn(request(AcpSessionOperation.NEW_SESSION, null));
        assertThat(result.sessionId()).isEqualTo("finally-created");
        var captor = org.mockito.ArgumentCaptor.forClass(AcpSessionOperation.class);
        verify(spied, times(3)).executeNodeTurnOnce(any(), captor.capture(), any());
        assertThat(captor.getAllValues()).containsOnly(AcpSessionOperation.NEW_SESSION);
    }

    @Test
    void preparedTurnRetriesTheSavedSessionWithBackoffBeforeReturningAnUnsentPrompt() {
        var spied = adapter(new AcpSessionResumeProperties());
        doNothing().when(spied).sleepBeforeRetry(any());
        Runnable sent = mock(Runnable.class);
        var prepared = new AcpPreparedTurn("saved-session", null, () -> {
            sent.run();
            return new AcpTurnResult("saved-session", null, "end_turn", "ok");
        }, () -> {});
        doAnswer(call -> {
            AtomicReference<String> session = call.getArgument(2);
            session.set("saved-session");
            throw new AcpRuntimeException("ACP_TIMEOUT", "preparation timed out after session/new");
        }).when(spied).prepareNodeTurnOnce(any(), eq(AcpSessionOperation.NEW_SESSION), any(), eq(true));
        doAnswer(call -> {
            AtomicReference<String> session = call.getArgument(2);
            assertThat(session.get()).isEqualTo("saved-session");
            return prepared;
        }).when(spied).prepareNodeTurnOnce(any(), eq(AcpSessionOperation.LOAD_SESSION), any(), eq(true));

        try (var result = spied.prepareNodeTurn(request(AcpSessionOperation.NEW_SESSION, null))) {
            assertThat(result).isSameAs(prepared);
            verify(spied).sleepBeforeRetry(Duration.ofSeconds(3));
            org.mockito.Mockito.verifyNoInteractions(sent);
            assertThat(spied.prompt(result).text()).isEqualTo("ok");
        }
        verify(sent).run();
    }

    @Test
    void backoffGrowsExponentiallyAndCaps() {
        AcpSessionResumeProperties props = new AcpSessionResumeProperties();
        assertThat(props.backoffForAttempt(1)).isEqualTo(Duration.ofSeconds(3));
        assertThat(props.backoffForAttempt(2)).isEqualTo(Duration.ofSeconds(6));
        assertThat(props.backoffForAttempt(3)).isEqualTo(Duration.ofSeconds(12));
        assertThat(props.backoffForAttempt(4)).isEqualTo(Duration.ofSeconds(24));
        assertThat(props.backoffForAttempt(5)).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.backoffForAttempt(9)).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void retryableCodesComeFromConfig() {
        AcpSessionResumeProperties props = new AcpSessionResumeProperties();
        assertThat(props.isRetryable("ACP_REQUEST_FAILED")).isTrue();
        assertThat(props.isRetryable("ACP_TIMEOUT")).isTrue();
        assertThat(props.isRetryable("ACP_CALL_FAILED")).isFalse();
        props.setEnabled(false);
        assertThat(props.isRetryable("ACP_TIMEOUT")).isFalse();
        props.setEnabled(true);
        props.setRetryableErrorCodes(java.util.List.of("ACP_CALL_FAILED"));
        assertThat(props.isRetryable("ACP_TIMEOUT")).isFalse();
        assertThat(props.isRetryable("ACP_CALL_FAILED")).isTrue();
    }
}

package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.externalgate.*;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalGateSettingsSnapshotTest {
    @Test
    void openingAfterAdapterEditUsesBindingAndStartsTimeoutAtOpening() {
        var executions = mock(ExternalGateExecutionRepository.class);
        var runs = mock(ExecutionRunRepository.class);
        var attempts = mock(ExecutionNodeExecutionRepository.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var callbacks = mock(OwnedExternalGateCallbackRepository.class);
        when(executions.save(any())).thenAnswer(call -> call.getArgument(0));
        var tx = new ExternalGateOpenTxService(executions, runs, attempts,
                mock(ExecutionRunScheduleRepository.class), queue, mock(AuditTxService.class),
                mock(AfterCommitHookDispatcher.class), new ExternalGateProperties());
        ReflectionTestUtils.setField(tx, "ownedCallbacks", callbacks);
        UUID projectId = UUID.randomUUID();
        var run = RunEntity.builder().id(UUID.randomUUID()).projectId(projectId).status(RunStatus.RUNNING).build();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).nodeId("gate")
                .nodeKind(NodeKind.EXTERNAL_GATE).status(NodeExecutionStatus.RUNNING).currentLine(true).build();
        var work = new RunWork(run.getId(), "owner", UUID.randomUUID(), 0, "gate", attempt.getId());
        when(queue.lockForTransition(work, RunStatus.RUNNING)).thenReturn(true);
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(attempts.findByIdAndRunId(attempt.getId(), run.getId())).thenReturn(Optional.of(attempt));
        var binding = binding();
        binding.setRunId(run.getId());
        binding.setNodeId("gate");
        var adapter = ExternalAdapterConfigEntity.builder().id(binding.getAdapterId()).projectId(projectId)
                .completionMode(ExternalGateCompletionMode.POLLING).completionTimeoutSeconds(3600).build();
        var openedAt = Instant.parse("2026-12-18T12:00:00Z");
        when(callbacks.databaseNow()).thenReturn(openedAt);

        assertThat(tx.openOwnedExternalGate(work, new ExternalGateRunPreparation.PreparedGate(binding, adapter))).isTrue();
        var captor = ArgumentCaptor.forClass(ExternalGateExecutionEntity.class);
        verify(executions).save(captor.capture());
        var execution = captor.getValue();
        assertThat(execution.getCompletionMode()).isEqualTo(ExternalGateCompletionMode.CALLBACK);
        assertThat(execution.getStartedAt()).isEqualTo(openedAt);
        assertThat(execution.getDeadlineAt()).isEqualTo(openedAt.plusSeconds(1800));
        assertThat(execution.getCallbackUrl()).contains(execution.getId().toString());
        assertThat(run.getStatus()).isEqualTo(RunStatus.WAITING_EXTERNAL_GATE);
        assertThat(attempt.getStatus()).isEqualTo(NodeExecutionStatus.WAITING_EXTERNAL_GATE);
    }

    @Test
    void onlyWhollyAbsentSnapshotMayFallBackToAdapter() {
        var adapter = ExternalAdapterConfigEntity.builder()
                .completionMode(ExternalGateCompletionMode.POLLING).completionTimeoutSeconds(3600).build();
        assertThat(ExternalGateSettingsSnapshot.from(new RunExternalGateBindingEntity(), adapter))
                .isEqualTo(new ExternalGateSettingsSnapshot(ExternalGateCompletionMode.POLLING, 3600));
        var partial = binding();
        partial.setCompletionTimeoutSeconds(null);
        assertThatThrownBy(() -> ExternalGateSettingsSnapshot.from(partial, adapter)).hasMessageContaining("incomplete");
    }

    @Test
    void missingCallbackTokenFailsBeforeResolvingSecret() {
        var adapters = mock(ExternalAdapterConfigRepository.class);
        var secrets = mock(SecretStorePort.class);
        when(adapters.lockById("jenkins@a")).thenReturn(Optional.of(ExternalAdapterConfigEntity.builder().build()));
        var access = new ExternalAdapterRuntimeAccess(adapters, secrets);
        assertThatThrownBy(() -> access.read("jenkins@a", ExternalGateCompletionMode.CALLBACK))
                .hasMessageContaining("CALLBACK_TOKEN_MISSING");
        verifyNoInteractions(secrets);
    }

    private RunExternalGateBindingEntity binding() {
        return RunExternalGateBindingEntity.builder().id(UUID.randomUUID()).adapterId("jenkins@a")
                .completionMode(ExternalGateCompletionMode.CALLBACK).completionTimeoutSeconds(1800).build();
    }
}

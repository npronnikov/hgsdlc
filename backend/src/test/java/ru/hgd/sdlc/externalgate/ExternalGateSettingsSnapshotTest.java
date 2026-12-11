package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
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
        when(executions.save(any())).thenAnswer(call -> call.getArgument(0));
        var tx = new ExternalGateTxService(executions, mock(ExternalGateExchangeRepository.class),
                mock(ExecutionRunRepository.class), mock(ExecutionNodeExecutionRepository.class),
                mock(AuditTxService.class), mock(AfterCommitHookDispatcher.class),
                new ObjectMapper(), new ExternalGateProperties(), mock(ExternalGateExchangeJournal.class));
        var binding = binding();
        var adapter = ExternalAdapterConfigEntity.builder().completionMode(ExternalGateCompletionMode.POLLING)
                .completionTimeoutSeconds(3600).pollIntervalSeconds(60).build();
        var openedAt = Instant.now();
        var execution = tx.openExternalGate(RunEntity.builder().id(UUID.randomUUID()).build(),
                NodeExecutionEntity.builder().id(UUID.randomUUID()).nodeId("gate").build(), binding, adapter).execution();
        assertThat(execution.getCompletionMode()).isEqualTo(ExternalGateCompletionMode.CALLBACK);
        assertThat(execution.getPollIntervalSeconds()).isEqualTo(10);
        assertThat(execution.getDeadlineAt()).isBetween(openedAt.plusSeconds(1800), Instant.now().plusSeconds(1800));
        assertThat(execution.getCallbackUrl()).contains(execution.getId().toString());
        adapter.setPollIntervalSeconds(90);
        assertThat(ExternalGateSettingsSnapshot.pollSeconds(execution, binding, adapter)).isEqualTo(10);
    }

    @Test
    void onlyWhollyAbsentSnapshotMayFallBackToAdapter() {
        var adapter = ExternalAdapterConfigEntity.builder().pollIntervalSeconds(60).build();
        assertThat(ExternalGateSettingsSnapshot.from(new RunExternalGateBindingEntity(), adapter).pollSeconds()).isEqualTo(60);
        var partial = binding();
        partial.setCompletionTimeoutSeconds(null);
        assertThatThrownBy(() -> ExternalGateSettingsSnapshot.from(partial, adapter)).hasMessageContaining("incomplete");
        assertThatThrownBy(() -> ExternalGateSettingsSnapshot.pollSeconds(new ExternalGateExecutionEntity(), binding(), adapter))
                .hasMessageContaining("missing execution");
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
                .completionMode(ExternalGateCompletionMode.CALLBACK).completionTimeoutSeconds(1800)
                .pollIntervalSeconds(10).build();
    }
}

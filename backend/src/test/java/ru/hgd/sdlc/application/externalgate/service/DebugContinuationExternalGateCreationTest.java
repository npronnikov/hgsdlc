package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DebugContinuationExternalGateCreationTest {
    @Test
    void openedGatePersistsRunEpochBeforeCallbackRegistration() {
        ExternalGateExecutionRepository gates = mock(ExternalGateExecutionRepository.class);
        when(gates.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        ExternalGateTxService tx = new ExternalGateTxService(gates, null,
                mock(ExecutionRunRepository.class), mock(ExecutionNodeExecutionRepository.class),
                mock(AuditTxService.class), mock(AfterCommitHookDispatcher.class),
                new ObjectMapper(), mock(ExternalGateProperties.class), mock(ExternalGateExchangeJournal.class));
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).debugContinuationEpoch(2).build();
        NodeExecutionEntity node = NodeExecutionEntity.builder().id(UUID.randomUUID()).nodeId("gate").build();
        RunExternalGateBindingEntity binding = RunExternalGateBindingEntity.builder().id(UUID.randomUUID())
                .adapterId("test@adapter").build();
        ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder()
                .completionTimeoutSeconds(60).completionMode(ExternalGateCompletionMode.POLLING).build();

        ExternalGateExecutionEntity opened = tx.openExternalGate(run, node, binding, adapter).execution();

        assertEquals(2, opened.getDebugContinuationEpoch());
        verify(gates).save(argThat(gate -> gate.getDebugContinuationEpoch() == 2));
    }
}

package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guard'ы статусов execution: терминальный гейт не воскресает из гонки с
 * cancelRun, а осиротевший после рестарта RESOLVING-claim возвращается в WAITING.
 */
class ExternalGateExecutionGuardAndRecoveryTest {

    private ExternalGateExecutionRepository executionRepository;
    private AuditTxService auditTxService;
    private ExternalGateTxService txService;

    private final UUID executionId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        executionRepository = mock(ExternalGateExecutionRepository.class);
        auditTxService = mock(AuditTxService.class);
        txService = new ExternalGateTxService(
                executionRepository,
                mock(ExternalGateExchangeRepository.class),
                mock(ExecutionRunRepository.class),
                mock(ExecutionNodeExecutionRepository.class),
                auditTxService,
                mock(AfterCommitHookDispatcher.class),
                new ObjectMapper(),
                mock(ExternalGateOpenTxService.class), mock(ExternalGateExchangeJournal.class));
    }

    private ExternalGateExecutionEntity execution(ExternalGateExecutionStatus status) {
        return ExternalGateExecutionEntity.builder()
                .id(executionId)
                .runId(UUID.randomUUID())
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("gate")
                .bindingId(UUID.randomUUID())
                .adapterId("jenkins@test")
                .providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING)
                .status(status)
                .deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now().minusSeconds(60))
                .build();
    }

    @Test
    void triggerAcceptedDoesNotResurrectCancelledGate() {
        ExternalGateExecutionEntity cancelled = execution(ExternalGateExecutionStatus.CANCELLED);
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(cancelled));

        ExternalGateExecutionEntity result = txService.triggerAccepted(executionId, "/queue/1", Instant.now());

        assertThat(result.getStatus()).isEqualTo(ExternalGateExecutionStatus.CANCELLED);
        verify(executionRepository, never()).save(any());
    }

    @Test
    void markDeliveryUnknownDoesNotResurrectResolvedGate() {
        ExternalGateExecutionEntity resolved = execution(ExternalGateExecutionStatus.RESOLVED);
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(resolved));

        ExternalGateExecutionEntity result = txService.markDeliveryUnknown(executionId, "reset by peer");

        assertThat(result.getStatus()).isEqualTo(ExternalGateExecutionStatus.RESOLVED);
        verify(executionRepository, never()).save(any());
    }

    @Test
    void recoverStuckResolvingReturnsClaimToWaitingWithPollingResumed() {
        ExternalGateExecutionEntity resolving = execution(ExternalGateExecutionStatus.RESOLVING);
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(resolving));
        when(executionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        txService.recoverStuckResolving(executionId, "resolving claim stuck over grace");

        ArgumentCaptor<ExternalGateExecutionEntity> captor =
                ArgumentCaptor.forClass(ExternalGateExecutionEntity.class);
        verify(executionRepository).save(captor.capture());
        ExternalGateExecutionEntity saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(ExternalGateExecutionStatus.WAITING);
        assertThat(saved.getNextPollAt()).isNotNull();
        assertThat(saved.getNextDispatchAt()).isNotNull();
        verify(auditTxService).appendAudit(any(), any(), any(),
                eq("external_gate_claim_recovered"), any(), anyString(), any());
    }

    @Test
    void recoverIgnoresExecutionNotInResolving() {
        when(executionRepository.findById(executionId))
                .thenReturn(Optional.of(execution(ExternalGateExecutionStatus.WAITING)));

        txService.recoverStuckResolving(executionId, "resolving claim stuck over grace");

        verify(executionRepository, never()).save(any());
        verify(auditTxService, never()).appendAudit(any(), any(), any(), anyString(), any(), any(), any());
    }

    @Test
    void interruptedTriggerBecomesDeliveryUnknownInsteadOfBeingDispatchedAgain() {
        ExternalGateExecutionEntity pending = execution(ExternalGateExecutionStatus.DISPATCH_PENDING);
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(pending));
        when(executionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(txService.beginDispatch(executionId)).isTrue();
        assertThat(pending.getStatus()).isEqualTo(ExternalGateExecutionStatus.DISPATCHING);

        txService.recoverDispatchAfterRestart(executionId);

        assertThat(pending.getStatus()).isEqualTo(ExternalGateExecutionStatus.DELIVERY_UNKNOWN);
        assertThat(pending.getNextDispatchAt()).isNull();
        assertThat(pending.getErrorCode()).isEqualTo("DELIVERY_UNKNOWN");
    }

    @Test
    void definiteTransportFailureCanRetryReservedDispatch() {
        ExternalGateExecutionEntity dispatching = execution(ExternalGateExecutionStatus.DISPATCHING);
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(dispatching));
        when(executionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        txService.scheduleDispatchRetry(executionId, Instant.now().plusSeconds(10));

        assertThat(dispatching.getStatus()).isEqualTo(ExternalGateExecutionStatus.DISPATCH_PENDING);
        assertThat(dispatching.getDispatchAttempts()).isEqualTo(1);
        assertThat(dispatching.getNextDispatchAt()).isNotNull();
    }
}

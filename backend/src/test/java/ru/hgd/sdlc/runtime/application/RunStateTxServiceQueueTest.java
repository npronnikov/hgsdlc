package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.GateApprovalTxService;
import ru.hgd.sdlc.application.execution.GateInputTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class RunStateTxServiceQueueTest {

    @Test
    void markRunQueuedTransitionsOnlyRunningRunAndRecordsReason() {
        UUID runId = UUID.randomUUID();
        Instant now = Instant.parse("2026-07-16T10:00:00Z");
        Fixture fixture = newFixture(now);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();
        Mockito.when(fixture.runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));

        RunEntity result = fixture.service.markRunQueued(runId, "acp_capacity");

        Assertions.assertEquals(RunStatus.QUEUED, result.getStatus());
        Assertions.assertEquals("acp_capacity", result.getQueuedReason());
        Assertions.assertEquals(now, result.getQueuedAt());
        Mockito.verify(fixture.runRepository).save(run);
        Mockito.verify(fixture.auditRepository).save(Mockito.argThat(event ->
                AuditEvent.RUN_QUEUED.equals(event.getEventType())
        ));
    }

    @Test
    void markRunResumedTransitionsQueuedRunOnceAndClearsQueueFields() {
        UUID runId = UUID.randomUUID();
        Fixture fixture = newFixture(Instant.parse("2026-07-16T10:00:00Z"));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.QUEUED)
                .queuedReason("acp_capacity")
                .queuedAt(Instant.parse("2026-07-16T09:55:00Z"))
                .build();
        Mockito.when(fixture.runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));

        boolean resumed = fixture.service.markRunResumed(runId, 0, 0, null);

        Assertions.assertTrue(resumed);
        Assertions.assertEquals(RunStatus.RUNNING, run.getStatus());
        Assertions.assertNull(run.getQueuedReason());
        Assertions.assertNull(run.getQueuedAt());
        Mockito.verify(fixture.runRepository).save(run);
        Mockito.verify(fixture.auditRepository).save(Mockito.argThat(event ->
                AuditEvent.RUN_RESUMED.equals(event.getEventType())
        ));
    }

    @Test
    void markRunResumedReturnsFalseWhenRunWasAlreadyPromoted() {
        UUID runId = UUID.randomUUID();
        Fixture fixture = newFixture(Instant.parse("2026-07-16T10:00:00Z"));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();
        Mockito.when(fixture.runRepository.findByIdForUpdate(runId)).thenReturn(Optional.of(run));

        boolean resumed = fixture.service.markRunResumed(runId, 0, 0, null);

        Assertions.assertFalse(resumed);
        Mockito.verify(fixture.runRepository, Mockito.never()).save(Mockito.any());
        Mockito.verify(fixture.auditRepository, Mockito.never()).save(Mockito.any());
    }

    private Fixture newFixture(Instant now) {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionAuditEventRepository auditRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        Mockito.when(clockPort.now()).thenReturn(now);
        Mockito.when(auditRepository.save(Mockito.any())).thenAnswer(invocation -> invocation.getArgument(0));
        ExecutionRunScheduleRepository schedules = Mockito.mock(ExecutionRunScheduleRepository.class);
        ExecutionNodeExecutionRepository attempts = Mockito.mock(ExecutionNodeExecutionRepository.class);
        var workerQueue = Mockito.mock(ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.class);
        var json = new JsonPayloads(new ObjectMapper());
        var hooks = Mockito.mock(AfterCommitHookDispatcher.class);
        var nodeTransitions = new RunNodeTransitionTxService(
                runRepository, schedules, attempts, auditRepository, workerQueue, json, clockPort, hooks);
        RunStateTxService service = new RunStateTxService(org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.service.RunCreationGuard.class),
                runRepository,
                schedules,
                attempts,
                Mockito.mock(ExecutionGateInstanceRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                json,
                clockPort,
                hooks,
                Mockito.mock(ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService.class),
                Mockito.mock(ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService.class)
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())),
                Mockito.mock(ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository.class),
                workerQueue,
                Mockito.mock(RunRecoveryTxService.class),
                nodeTransitions,
                Mockito.mock(GateInputTxService.class), Mockito.mock(GateApprovalTxService.class));
        return new Fixture(service, runRepository, auditRepository);
    }

    private record Fixture(
            RunStateTxService service,
            ExecutionRunRepository runRepository,
            ExecutionAuditEventRepository auditRepository
    ) {
    }
}

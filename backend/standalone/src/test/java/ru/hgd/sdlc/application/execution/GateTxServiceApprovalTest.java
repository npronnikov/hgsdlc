package ru.hgd.sdlc.application.execution;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

class GateTxServiceApprovalTest {
    private final UUID runId = UUID.randomUUID();
    private final UUID gateId = UUID.randomUUID();
    private final UUID executionId = UUID.randomUUID();
    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository executionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
    private final ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
    private final ExecutionAuditEventRepository auditRepository = Mockito.mock(ExecutionAuditEventRepository.class);
    private final GateTxService service = new GateTxService(
            runRepository,
            executionRepository,
            gateRepository,
            auditRepository,
            new JsonPayloads(new ObjectMapper()),
            Mockito.mock(AfterCommitHookDispatcher.class)
    , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));

    private RunEntity run;
    private GateInstanceEntity gate;
    private NodeExecutionEntity execution;

    @BeforeEach
    void setUp() {
        run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .currentNodeId("review")
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}")
                .build();
        gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("TEAM_MEMBER")
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\"}")
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .openedAt(Instant.now())
                .resourceVersion(7L)
                .build();
        execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review")
                .nodeKind("human_approval")
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.now())
                .build();
        when(runRepository.findById(runId)).thenReturn(java.util.Optional.of(run));
        when(gateRepository.findById(gateId)).thenReturn(java.util.Optional.of(gate));
        when(executionRepository.findByIdAndRunId(executionId, runId))
                .thenReturn(java.util.Optional.of(execution));
        when(auditRepository.save(Mockito.any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void lowLevelReworkCannotCloseAnActiveReview() {
        gate.setStatus(GateStatus.REVIEW_IN_PROGRESS);
        assertThrows(ConflictException.class, () -> service.requestRework(runId, gateId, executionId,
                "operator", "keep", "Comment", "Instruction", "new_session", "new_session", List.of()));
    }

    @Test
    void staleExpectedVersionIsRejectedBeforeApprovalWrites() {
        assertThrows(ConflictException.class, () -> service.approveGate(command(6L)));

        verify(gateRepository, never()).save(Mockito.any());
        verify(auditRepository, never()).save(Mockito.any());
    }

    @Test
    void changedStatusAndOwnershipRelationshipsAreRejectedInFinalTransaction() {
        gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
        gate.setNodeExecutionId(UUID.randomUUID());

        assertThrows(ConflictException.class, () -> service.approveGate(command(7L)));
        verify(gateRepository, never()).save(Mockito.any());
    }

    @Test
    void changedRunAndNodeRelationshipIsRejectedInFinalTransaction() {
        run.setCurrentNodeId("other-node");
        execution.setNodeId("other-node");

        assertThrows(ConflictException.class, () -> service.approveGate(command(7L)));
        verify(gateRepository, never()).save(Mockito.any());
    }

    @Test
    void optimisticPersistenceConflictIsNormalizedToDomainConflict() {
        Mockito.doThrow(new ObjectOptimisticLockingFailureException(GateInstanceEntity.class, gateId))
                .when(runRepository).flush();

        assertThrows(ConflictException.class, () -> service.approveGate(command(7L)));
        verify(gateRepository).save(gate);
        verify(auditRepository).save(Mockito.any(AuditEventEntity.class));
    }

    private GateTxService.GateApprovalCommand command(long expectedVersion) {
        return new GateTxService.GateApprovalCommand(
                runId,
                gateId,
                executionId,
                "review",
                expectedVersion,
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                "approver",
                "Approved",
                List.of()
        );
    }
}

package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.executor.HumanApprovalNodeExecutor;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.UUID;

class HumanApprovalNodeExecutorTest {

    @Test
    void nodeKindIsHumanApproval() {
        Assertions.assertEquals("human_approval", new HumanApprovalNodeExecutor().nodeKind());
    }

    @Test
    void executeOpensApprovalGateAndReturnsFalse() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .title("Review")
                .nodeKind("human_approval")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("review-node")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        // gate opened → returns false (loop pauses)
        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_DECISION
        )).thenReturn(false);

        boolean result = new HumanApprovalNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertFalse(result);
        Mockito.verify(stepService).skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_DECISION
        );
    }

    @Test
    void executeReturnsTrueWhenGateIsSkipped() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .skipGates(true)
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .nodeKind("human_approval")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .startedAt(Instant.now())
                .build();

        // gate skipped → returns true (loop continues)
        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_DECISION
        )).thenReturn(true);

        boolean result = new HumanApprovalNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertTrue(result);
    }
}

package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.executor.HumanInputNodeExecutor;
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

class HumanInputNodeExecutorTest {

    @Test
    void nodeKindIsHumanInput() {
        Assertions.assertEquals("human_input", new HumanInputNodeExecutor().nodeKind());
    }

    @Test
    void executeOpensInputGateAndReturnsFalse() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("input-node")
                .title("Collect Input")
                .nodeKind("human_input")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("input-node")
                .nodeKind("human_input")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
        )).thenReturn(false);

        boolean result = new HumanInputNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertFalse(result);
        Mockito.verify(stepService).skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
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
                .id("input-node")
                .nodeKind("human_input")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
        )).thenReturn(true);

        boolean result = new HumanInputNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertTrue(result);
    }
}

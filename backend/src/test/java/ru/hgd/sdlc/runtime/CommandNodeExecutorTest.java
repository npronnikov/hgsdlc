package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.executor.CommandNodeExecutor;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.UUID;

class CommandNodeExecutorTest {

    @Test
    void nodeKindIsCommand() {
        Assertions.assertEquals("command", new CommandNodeExecutor().nodeKind());
    }

    @Test
    void executeDelegatesToStepServiceExecuteCommandNode() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("cmd-node")
                .title("Run Command")
                .nodeKind("command")
                .checkpointBeforeRun(false)
                .instruction("echo hello")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("cmd-node")
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.executeCommandNode(run, node, execution)).thenReturn(true);

        boolean result = new CommandNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertTrue(result);
        Mockito.verify(stepService).executeCommandNode(run, node, execution);
    }

    @Test
    void executeReturnsFalseWhenStepServiceReturnsFalse() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING).build();
        NodeModel node = NodeModel.builder().id("cmd-node").nodeKind("command").build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.executeCommandNode(run, node, execution)).thenReturn(false);

        boolean result = new CommandNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertFalse(result);
    }
}

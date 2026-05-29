package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;

class NodeLogServicePortTest {

    @Test
    void readsRawLogViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot("/tmp/runtime-" + runId).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("command-node")
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("command-node")
                .resolve("attempt-1")
                .resolve("command.stdout.log");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("hello", result.content());
        Assertions.assertEquals(5L, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void parsesAiChunkViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot("/tmp/runtime-" + runId).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("ai-node")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .finishedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("ai-node")
                .resolve("attempt-2")
                .resolve("agent.stdout.log");

        String jsonLine = "{\"type\":\"result\",\"output_text\":\"Generated\"}\n";
        byte[] bytes = jsonLine.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("Generated", result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertFalse(result.running());
    }

    @Test
    void parsesCodexAiChunkViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-" + runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("codex-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("codex-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"thread.started","thread_id":"019e75cd-25f5-7090-bae7-7896b190476b"}
                {"type":"item.completed","item":{"id":"item_0","type":"agent_message","text":"Что делает проект"}}
                {"type":"item.completed","item":{"id":"item_1","type":"command_execution","command":"pwd","aggregated_output":"/tmp/workspace\\n","exit_code":0,"status":"completed"}}
                {"type":"item.completed","item":{"id":"item_2","type":"command_execution","command":"rg missing","aggregated_output":"not found\\n","exit_code":1,"status":"failed"}}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("Что делает проект\n$ pwd\n$ rg missing\nnot found\n", result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }
}

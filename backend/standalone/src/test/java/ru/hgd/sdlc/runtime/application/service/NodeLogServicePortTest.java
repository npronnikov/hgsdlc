package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.service.NodeLogService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;

class NodeLogServicePortTest {

    private record StreamFixture(NodeLogService service, WorkspacePort workspacePort, Path logPath,
                                 UUID runId, UUID nodeExecutionId) {}

    private StreamFixture streamFixture() {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot(workspaceRoot(runId).toString()).build();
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
        return new StreamFixture(service, workspacePort, logPath, runId, nodeExecutionId);
    }

    @Test
    void resumesAByteAtATimeWithoutEmittingBrokenUtf8AndPreservesCrlf() throws Exception {
        var log = streamFixture();
        byte[] bytes = "🚀\r\n".getBytes(StandardCharsets.UTF_8);
        long offset = 0;
        var text = new StringBuilder();
        for (int length = 1; length <= bytes.length; length++) {
            var info = new WorkspacePort.LogFileInfo(length, "same-file");
            Mockito.when(log.workspacePort().inspectLogFile(log.logPath())).thenReturn(Optional.of(info));
            byte[] data = java.util.Arrays.copyOfRange(bytes, (int) offset, length);
            Mockito.when(log.workspacePort().readChunk(log.logPath(), offset, data.length))
                    .thenReturn(new WorkspacePort.ReadChunkResult(offset, length, data, data.length));
            var window = log.service().openWindow(log.runId(), log.nodeExecutionId(), offset, NodeLogSource.STDOUT);
            var part = window.reader().read(offset);
            if (length < 4) {
                Assertions.assertEquals(0, part.offset());
            }
            text.append(part.content());
            offset = part.offset();
        }
        Assertions.assertEquals("🚀\r\n", text.toString());
        Assertions.assertEquals(bytes.length, offset);
    }

    @Test
    void rejectsAReplacementBetweenReadingTheBlockAndForwardingIt() throws Exception {
        var log = streamFixture();
        Mockito.when(log.workspacePort().inspectLogFile(log.logPath()))
                .thenReturn(Optional.of(new WorkspacePort.LogFileInfo(4, "first")))
                .thenReturn(Optional.of(new WorkspacePort.LogFileInfo(4, "second")));
        Mockito.when(log.workspacePort().readChunk(log.logPath(), 0L, 4))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, 4, new byte[4], 4));
        var window = log.service().openWindow(log.runId(), log.nodeExecutionId(), 0L, NodeLogSource.STDOUT);
        Assertions.assertThrows(IOException.class, () -> window.reader().read(0));
    }

    @Test
    void propagatesMetadataAndChunkFailuresInsteadOfReportingAnEmptyLog() throws Exception {
        var log = streamFixture();
        Mockito.when(log.workspacePort().inspectLogFile(log.logPath()))
                .thenThrow(new AccessDeniedException("log"))
                .thenReturn(Optional.of(new WorkspacePort.LogFileInfo(4, "same-file")));
        Assertions.assertThrows(AccessDeniedException.class,
                () -> log.service().openWindow(log.runId(), log.nodeExecutionId(), 0L, NodeLogSource.STDOUT));
        Mockito.when(log.workspacePort().readChunk(log.logPath(), 0L, 4)).thenThrow(new IOException("reader failed"));
        var window = log.service().openWindow(log.runId(), log.nodeExecutionId(), 0L, NodeLogSource.STDOUT);
        Assertions.assertThrows(IOException.class, () -> window.reader().read(0));
    }

    @Test
    void readsRawLogViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot(workspaceRoot(runId).toString()).build();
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
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        NodeLogService service = new NodeLogService(
                runRepository,
                nodeExecutionRepository,
                new RunWorkspacePaths(settingsService, workspaceFs),
                new ObjectMapper(),
                workspacePort
        );

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot(workspaceRoot(runId).toString()).build();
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
    void parsesAcpNdjsonBeforeLegacyAgentParser() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"codex\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("ai-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .finishedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("ai-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"agent_thought_chunk","data":"checking"}
                {"type":"agent_thought_chunk","data":" files"}
                {"type":"tool_call","data":{"tool_call_id":"tool-1","title":"rg","kind":"search","status":"started"}}
                {"type":"tool_call_update","data":{"tool_call_id":"tool-1","status":"completed"}}
                {"type":"agent_message_chunk","data":"Hello "}
                {"type":"agent_message_chunk","data":"world"}
                {"type":"done","data":"end_turn"}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("""
                checking files
                [tool] rg - started
                [tool] tool-1 - completed
                Hello world
                [done] end_turn
                """, result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertFalse(result.running());
    }

    @Test
    void parsesCodexAiChunkWithoutToolUseViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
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
                {"type":"item.completed","item":{"id":"item_reasoning","type":"reasoning","text":"Изучаю проект"}}
                {"type":"item.completed","item":{"id":"item_0","type":"agent_message","text":"Что делает проект"}}
                {"type":"item.completed","item":{"id":"item_1","type":"command_execution","command":"pwd","aggregated_output":"/tmp/workspace\\n","exit_code":0,"status":"completed"}}
                {"type":"item.completed","item":{"id":"item_2","type":"command_execution","command":"rg missing","aggregated_output":"not found\\n","exit_code":1,"status":"failed"}}
                {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("Изучаю проект\nЧто делает проект\nГотово\n", result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void parsesClaudeAiChunkWithoutToolUseViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"claude\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("claude-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("claude-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"system","subtype":"init","session_id":"d3bf891f-f922-49c0-80bd-35f83735b750"}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"thinking","thinking":"Изучаю структуру проекта.","signature":"hidden"}]}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"toolu_1","name":"Bash","input":{"command":"ls /tmp/workspace","description":"List project root"}}]}}
                {"type":"user","message":{"role":"user","content":[{"tool_use_id":"toolu_1","type":"tool_result","content":"CLAUDE.md\\nREADME.md","is_error":false}]},"tool_use_result":{"stdout":"CLAUDE.md\\nREADME.md","stderr":"","interrupted":false}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"toolu_2","name":"Read","input":{"file_path":"/tmp/workspace/backend/app/main.py"}}]}}
                {"type":"user","message":{"role":"user","content":[{"tool_use_id":"toolu_2","type":"tool_result","content":"1\\tfrom fastapi import FastAPI\\n2\\tapp = FastAPI()","is_error":false}]}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готовлю архитектурную документацию."}]}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готово. Создал docs/architecture.md."}]}}
                {"type":"result","subtype":"success","is_error":false,"result":"Готово. Создал docs/architecture.md."}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("""
                Thinking: Изучаю структуру проекта.
                Bash: List project root
                $ ls /tmp/workspace
                Read: /tmp/workspace/backend/app/main.py
                Assistant: Готовлю архитектурную документацию.
                Assistant: Готово. Создал docs/architecture.md.
                """, result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void parsesQwenAssistantMessageChunkViaWorkspacePort() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("qwen-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("qwen-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"message","role":"assistant","content":[{"type":"thinking","thinking":"Думаю."},{"type":"text","text":"Пишу."}]}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готово."}]}}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("Думаю.\nПишу.\nГотово.\n", result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void qwenLogDoesNotDuplicateAssistantAndResultAfterStreamingDeltas() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("qwen-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("qwen-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"Изучаю проект\\n"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"Готово. Создана архитектурная документация.\\n"}}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готово. Создана архитектурная документация."}]}}
                {"type":"result","result":"Готово. Создана архитектурная документация."}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("""
                Изучаю проект
                Готово. Создана архитектурная документация.
                """, result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void deduplicatesGigacodeFinalResultWhenAssistantAlreadyContainsSameText() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"gigacode\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("gigacode-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("gigacode-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"stream_event","event":{"type":"content_block_stop","index":0}}
                {"type":"assistant","message":{"id":"6959a21f-481b-4e97-8853-46d0cf8b928b","type":"message","role":"assistant","model":"vllm/DeepSeek-V4-Flash","content":[{"type":"text","text":"Ревью завершено. Итог:\\n\\nОсновная проблема: отсутствует тест."}],"usage":{"input_tokens":48004,"output_tokens":150,"cache_read_input_tokens":0,"total_tokens":48154}}}
                {"type":"stream_event","event":{"type":"message_stop"}}
                {"type":"result","subtype":"success","result":"Ревью завершено. Итог:\\n\\nОсновная проблема: отсутствует тест.","usage":{"input_tokens":660582,"output_tokens":5300,"cache_read_input_tokens":0,"total_tokens":665882}}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals("Ревью завершено. Итог:\n\nОсновная проблема: отсутствует тест.\n", result.content());
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void gigacodeLogSkipsWhitespaceOnlyMessagesAndThinkSuffixBeforeDeduplication() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"gigacode\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("gigacode-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("gigacode-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"\\n\\n"}}}
                {"type":"assistant","message":{"type":"message","role":"assistant","content":[{"type":"text","text":"\\n\\n"}],"usage":{"input_tokens":0,"output_tokens":0}}}
                {"type":"assistant","message":{"type":"message","role":"assistant","content":[{"type":"text","text":"The paths differ — the project root is `/tmp/workspace/...` but my `file_path` used `/private` which is wrong. Let me use the correct absolute path:\\n\\n</think>"}],"usage":{"input_tokens":0,"output_tokens":0}}}
                {"type":"result","subtype":"success","result":"The paths differ — the project root is `/tmp/workspace/...` but my `file_path` used `/private` which is wrong. Let me use the correct absolute path:","usage":{"input_tokens":571450,"output_tokens":5079,"total_tokens":576529}}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals(
                "The paths differ — the project root is `/tmp/workspace/...` but my `file_path` used `/private` which is wrong. Let me use the correct absolute path:\n",
                result.content()
        );
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    @Test
    void gigacodeLogDoesNotDuplicateAssistantMessageAfterStreamingDeltas() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID nodeExecutionId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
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
                .workspaceRoot(workspaceRoot(runId).toString())
                .flowSnapshotJson("{\"coding_agent\":\"gigacode\"}")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("gigacode-node")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path logPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("gigacode-node")
                .resolve("attempt-1")
                .resolve("agent.stdout.log");

        String jsonLines = """
                {"type":"stream_event","event":{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}}
                {"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Let"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":" me study"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":" the project"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":" codebase"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":" — backend and frontend — to understand what exists and what needs to change\\n"}}}
                {"type":"assistant","message":{"id":"8031502e-1277-44dc-9f2f-48bf0b6f3e23","type":"message","role":"assistant","content":[{"type":"text","text":"Let me study the project codebase — backend and frontend — to understand what exists and what needs to change\\n"}],"stop_reason":null,"usage":{"input_tokens":0,"output_tokens":0}}}
                """;
        byte[] bytes = jsonLines.getBytes(StandardCharsets.UTF_8);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(execution));
        Mockito.when(workspacePort.exists(logPath)).thenReturn(true);
        Mockito.when(workspacePort.readChunk(logPath, 0L, 256 * 1024))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));

        NodeLogResult result = service.readNodeLog(runId, nodeExecutionId, 0L);

        Assertions.assertEquals(
                "Let me study the project codebase — backend and frontend — to understand what exists and what needs to change\n",
                result.content()
        );
        Assertions.assertEquals(bytes.length, result.offset());
        Assertions.assertTrue(result.running());
    }

    private Path workspaceRoot(UUID runId) {
        return Path.of("build", "node-log-test", "runtime-" + runId).toAbsolutePath().normalize();
    }
}

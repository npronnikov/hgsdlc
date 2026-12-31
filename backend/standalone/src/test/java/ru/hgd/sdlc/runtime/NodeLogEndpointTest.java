package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class NodeLogEndpointTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    private String authToken;

    private UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        projectId = createProject("file:///unused.git").getId();
        authToken = loginAsTestUser();
    }

    @Test
    void validatesOwnershipOfTheRequestedAttemptBeforeOpeningAStream() throws Exception {
        RunEntity run = createRun("logger", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "logger", "command", 1, NodeExecutionStatus.SUCCEEDED);
        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), UUID.randomUUID())
                        .header("Authorization", "Bearer " + authToken)
                        .param("stream", "true"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .param("stream", "true"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void skipsOldBytesAndResumesAtAWholeLineWhenReaderFallsBehind() throws Exception {
        RunEntity run = createRun("logger", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "logger", "command", 1, NodeExecutionStatus.SUCCEEDED);
        Path dir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/logger/attempt-1");
        Files.createDirectories(dir);
        int limit = 3 * 1024 * 1024;
        String prefix = "old data".repeat(900_000) + "\n";
        String tail = "a".repeat(limit - 8) + "🚀 end";
        Files.writeString(dir.resolve("command.stderr.log"), prefix + tail);
        String body = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr").param("stream", "true").param("offset", "17"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = body.lines().toList();
        Assertions.assertEquals(13, frames.size());
        Assertions.assertEquals(prefix.length(), objectMapper.readTree(frames.getFirst()).get("from").asLong());
        var text = new StringBuilder();
        for (String frame : frames) {
            text.append(objectMapper.readTree(frame).get("content").asText());
        }
        Assertions.assertEquals(tail, text.toString());
        Assertions.assertEquals(prefix.length() + limit,
                objectMapper.readTree(frames.getLast()).get("offset").asLong());
    }

    @Test
    void reportsStderrAndDistinguishesMissingEmptyAppendedAndReplacedLogs() throws Exception {
        RunEntity run = createRun("logger", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "logger", "command", 1, NodeExecutionStatus.SUCCEEDED);
        Path dir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/logger/attempt-1");
        Files.createDirectories(dir);
        var stdout = dir.resolve("command.stdout.log");
        var stderr = dir.resolve("command.stderr.log");
        var missing = logEnd(run.getId(), execution.getId());
        Assertions.assertTrue(missing.get("fileId").isNull());
        Assertions.assertFalse(missing.get("hasStderr").asBoolean());

        Files.createFile(stdout);
        Files.createFile(stderr);
        var empty = logEnd(run.getId(), execution.getId());
        Assertions.assertTrue(empty.get("fileId").isTextual());
        Assertions.assertFalse(empty.get("hasStderr").asBoolean());
        Files.writeString(stdout, "first");
        Files.writeString(stderr, "late error");
        var grown = logEnd(run.getId(), execution.getId());
        Assertions.assertEquals(empty.get("fileId"), grown.get("fileId"));
        Assertions.assertTrue(grown.get("hasStderr").asBoolean());

        Path other = Files.writeString(dir.resolve("replacement"), "other");
        Files.move(other, stdout, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        var replaced = logEnd(run.getId(), execution.getId());
        Assertions.assertNotEquals(grown.get("fileId"), replaced.get("fileId"));
        Assertions.assertEquals(grown.get("size"), replaced.get("size"));
    }

    private JsonNode logEnd(UUID runId, UUID attemptId) throws Exception {
        var response = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", runId, attemptId)
                        .header("Authorization", "Bearer " + authToken)
                        .param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response.lines().toList().getLast());
    }

    @Test
    void legacyAndStreamedStderrAgreeForTheSameByteCursor() throws Exception {
        RunEntity run = createRun("logger", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "logger", "command", 1, NodeExecutionStatus.SUCCEEDED);
        Path dir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/logger/attempt-1");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("command.stderr.log"), "prefix\nlast line", StandardCharsets.UTF_8);
        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr").param("offset", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("last line"))
                .andExpect(jsonPath("$.data.offset").value(16))
                .andExpect(jsonPath("$.data.running").value(false));
        String body = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr").param("offset", "7").param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = body.lines().toList();
        Assertions.assertEquals("last line", objectMapper.readTree(frames.getFirst()).get("content").asText());
        Assertions.assertEquals(16, objectMapper.readTree(frames.getLast()).get("offset").asLong());
    }

    @Test
    void streamsMultipleBlocksAndEndsAtTheFileLength() throws Exception {
        RunEntity run = createRun("logger", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "logger", "command", 1, NodeExecutionStatus.SUCCEEDED);
        Path dir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/logger/attempt-1");
        Files.createDirectories(dir);
        String content = "x".repeat(256 * 1024 - 1) + "🚀 последняя строка";
        Files.writeString(dir.resolve("command.stderr.log"), content);
        String body = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr").param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = body.lines().toList();
        Assertions.assertEquals(3, frames.size());
        Assertions.assertEquals(content, objectMapper.readTree(frames.get(0)).get("content").asText()
                + objectMapper.readTree(frames.get(1)).get("content").asText());
        JsonNode end = objectMapper.readTree(frames.getLast());
        Assertions.assertEquals("end", end.get("type").asText());
        Assertions.assertEquals(content.getBytes(StandardCharsets.UTF_8).length, end.get("offset").asLong());
        Assertions.assertFalse(end.get("running").asBoolean());
        Assertions.assertTrue(end.get("complete").asBoolean());
    }

    @Test
    void aiNodeLogStreamsParsedDeltasByOffset() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", true);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.RUNNING);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);

        String logContent = """
                {"type":"system","subtype":"init"}
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"П"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"ривет"}}}
                {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":" мир"}}}
                {"type":"result","result":"!"}
                """;
        String tailWithoutNewline = "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"?\"}}}";
        Files.writeString(nodeDir.resolve("agent.stdout.log"), logContent + tailWithoutNewline, StandardCharsets.UTF_8);

        var streamed = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var end = objectMapper.readTree(streamed.lines().toList().getLast());
        Assertions.assertFalse(end.get("complete").asBoolean());
        Assertions.assertTrue(end.get("running").asBoolean());
        Assertions.assertEquals(logContent.getBytes(StandardCharsets.UTF_8).length,
                end.get("offset").asLong());

        String firstResponseBody = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("Привет мир!"))
                .andExpect(jsonPath("$.data.running").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode firstResponse = objectMapper.readTree(firstResponseBody);
        long firstOffset = firstResponse.path("data").path("offset").asLong();
        long expectedFirstOffset = (logContent).getBytes(StandardCharsets.UTF_8).length;
        Assertions.assertEquals(expectedFirstOffset, firstOffset);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("offset", String.valueOf(firstOffset)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("?"))
                .andExpect(jsonPath("$.data.offset").value((int) (expectedFirstOffset + tailWithoutNewline.getBytes(StandardCharsets.UTF_8).length)))
                .andExpect(jsonPath("$.data.running").value(true));
    }

    @Test
    void suppressesARepeatedResultAcrossBlocksButAdvancesItsByteCursor() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        String message = "{\"type\":\"result\",\"result\":\"hello\"}";
        String first = message + " ".repeat(256 * 1024 - message.length() - 2) + "\r\n";
        Files.writeString(nodeDir.resolve("agent.stdout.log"), first + message);
        var response = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken).param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = response.lines().toList();
        Assertions.assertEquals(3, frames.size());
        var firstBlock = objectMapper.readTree(frames.getFirst());
        var secondBlock = objectMapper.readTree(frames.get(1));
        Assertions.assertEquals("hello", firstBlock.get("content").asText());
        Assertions.assertEquals("", secondBlock.get("content").asText());
        Assertions.assertEquals(first.length() + message.length(), secondBlock.get("offset").asLong());
        Assertions.assertTrue(objectMapper.readTree(frames.getLast()).get("complete").asBoolean());
    }

    @Test
    void reportsAnOversizedAiEventWithoutEmittingItsPayload() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        Files.writeString(nodeDir.resolve("agent.stdout.log"), "x".repeat(3 * 1024 * 1024 + 1));
        var response = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken).param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = response.lines().toList();
        Assertions.assertEquals(1, frames.size());
        var end = objectMapper.readTree(frames.getFirst());
        Assertions.assertEquals("end", end.get("type").asText());
        Assertions.assertTrue(end.get("oversizedEvent").asBoolean());
        Assertions.assertTrue(end.get("complete").asBoolean());
        Assertions.assertEquals(3 * 1024 * 1024 + 1, end.get("offset").asLong());
        Assertions.assertEquals("", end.get("content").asText());
        Files.writeString(nodeDir.resolve("agent.stdout.log"), "continuation\nnext record\n",
                java.nio.file.StandardOpenOption.APPEND);
        var resumed = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken).param("stream", "true").param("offset", end.get("offset").asText()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var first = objectMapper.readTree(resumed.lines().findFirst().orElseThrow());
        Assertions.assertEquals("next record\n", first.get("content").asText());
    }

    @Test
    void startsLargeAiLogAtACompleteRecord() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        // A sparse file makes a large gap cheap to exercise.
        try (var log = new java.io.RandomAccessFile(nodeDir.resolve("agent.stdout.log").toFile(), "rw")) {
            log.seek(100L * 1024 * 1024);
            log.write("discard partial record\nпоследняя запись\n".getBytes(StandardCharsets.UTF_8));
        }
        var response = mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken).param("stream", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var frames = response.lines().toList();
        Assertions.assertEquals(2, frames.size());
        var first = objectMapper.readTree(frames.getFirst());
        Assertions.assertEquals("последняя запись\n", first.get("content").asText());
        Assertions.assertEquals(100L * 1024 * 1024 + "discard partial record\n".length(),
                first.get("from").asLong());
    }

    @Test
    void aiNodeLogIncludesNonJsonLines() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        Files.writeString(nodeDir.resolve("agent.stdout.log"), "plain stderr-like warning\n", StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("plain stderr-like warning\n"))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    @Test
    void codexAiNodeLogRendersReasoningAndMessagesByRawOffset() throws Exception {
        RunEntity run = createRun("codex-writer", "ai", "codex", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "codex-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("codex-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);

        String logContent = """
                {"type":"thread.started","thread_id":"019e75cd-25f5-7090-bae7-7896b190476b"}
                {"type":"item.completed","item":{"id":"item_reasoning","type":"reasoning","text":"Изучаю проект"}}
                {"type":"item.completed","item":{"id":"item_0","type":"agent_message","text":"Что делает проект"}}
                {"type":"item.completed","item":{"id":"item_1","type":"command_execution","command":"pwd","aggregated_output":"/tmp/workspace\\n","exit_code":0,"status":"completed"}}
                {"type":"item.completed","item":{"id":"item_2","type":"command_execution","command":"rg missing","aggregated_output":"not found\\n","exit_code":1,"status":"failed"}}
                {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}
                """;
        Files.writeString(nodeDir.resolve("agent.stdout.log"), logContent, StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("Изучаю проект\nЧто делает проект\nГотово\n"))
                .andExpect(jsonPath("$.data.offset").value(logContent.getBytes(StandardCharsets.UTF_8).length))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    @Test
    void claudeAiNodeLogHidesToolUseAndRendersAgentText() throws Exception {
        RunEntity run = createRun("claude-writer", "ai", "claude", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "claude-writer", "ai", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("claude-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);

        String logContent = """
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"toolu_1","name":"Bash","input":{"command":"ls /tmp/workspace","description":"List project root"}}]}}
                {"type":"user","message":{"role":"user","content":[{"tool_use_id":"toolu_1","type":"tool_result","content":"README.md","is_error":false}]}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готовлю архитектурную документацию."}]}}
                {"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Готово. Создал docs/architecture.md."}]}}
                {"type":"result","subtype":"success","is_error":false,"result":"Готово. Создал docs/architecture.md."}
                """;
        Files.writeString(nodeDir.resolve("agent.stdout.log"), logContent, StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("""
                        Bash: List project root
                        $ ls /tmp/workspace
                        Assistant: Готовлю архитектурную документацию.
                        Assistant: Готово. Создал docs/architecture.md.
                        """))
                .andExpect(jsonPath("$.data.offset").value(logContent.getBytes(StandardCharsets.UTF_8).length))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    @Test
    void aiNodeStderrSourceReturnsRawStderrLog() throws Exception {
        RunEntity run = createRun("ai-writer", "ai", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "ai-writer", "ai", 1, NodeExecutionStatus.FAILED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("ai-writer").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        Files.writeString(nodeDir.resolve("agent.stdout.log"), "agent finished\n", StandardCharsets.UTF_8);
        // a JSON-looking line pins the RAW routing: the AI stdout parser would render it as plain text
        String stderrContent = "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\","
                + "\"delta\":{\"type\":\"text_delta\",\"text\":\"masked\"}}}\nfatal: agent crashed\n";
        Files.writeString(nodeDir.resolve("agent.stderr.log"), stderrContent, StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value(stderrContent))
                .andExpect(jsonPath("$.data.offset").value(stderrContent.getBytes(StandardCharsets.UTF_8).length))
                .andExpect(jsonPath("$.data.running").value(false));

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("agent finished\n"))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    @Test
    void commandNodeStderrSourceReturnsCommandStderrLog() throws Exception {
        RunEntity run = createRun("cmd", "command", "qwen", false);
        NodeExecutionEntity execution = createNodeExecution(run.getId(), "cmd", "command", 1, NodeExecutionStatus.SUCCEEDED);
        Path nodeDir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("nodes").resolve("cmd").resolve("attempt-1");
        Files.createDirectories(nodeDir);
        Files.writeString(nodeDir.resolve("command.stderr.log"), "rm: nonexistent\n", StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("rm: nonexistent\n"))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    private RunEntity createRun(String nodeId, String nodeKind, String codingAgent, boolean atLoggedAttempt) {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("test-flow")
                .flowSnapshotJson("""
                        {"coding_agent":"%s","nodes":[{"id":"%s","node_kind":"%s"},
                          {"id":"next","node_kind":"command"}]}
                        """.formatted(codingAgent, nodeId, nodeKind))
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.RUNNING)
                .currentNodeId(atLoggedAttempt ? nodeId : "next")
                .featureRequest("test feature request")
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        run = persistOwnedRunFixture(run);
        if (!atLoggedAttempt) {
            createNodeExecution(run.getId(), "next", "command", 1, NodeExecutionStatus.RUNNING);
        }
        return run;
    }

    private NodeExecutionEntity createNodeExecution(
            UUID runId,
            String nodeId,
            String nodeKind,
            int attemptNo,
            NodeExecutionStatus status
    ) {
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(attemptNo)
                .currentLine(true)
                .status(status)
                .startedAt(Instant.now())
                .finishedAt(status == NodeExecutionStatus.RUNNING ? null : Instant.now())
                .build();
        return nodeExecutionRepository.save(execution);
    }

}

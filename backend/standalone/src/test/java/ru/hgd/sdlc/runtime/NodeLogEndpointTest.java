package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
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
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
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
    void snapshotAndDiagnosisRequireAuthenticationAndMaskLogOutput() throws Exception {
        RunEntity run = createRun("build", "command", "qwen", true);
        var attempt = createNodeExecution(run.getId(), "build", "command", 1, NodeExecutionStatus.RUNNING);
        Path dir = Path.of(run.getWorkspaceRoot(), ".hgsdlc", "nodes", "build", "attempt-1");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("command.stderr.log"), "private first line\n" + "password=secretvalue\n".repeat(8));
        String endpoint = "/api/runs/{runId}/nodes/{attempt}/log-snapshot";
        mockMvc.perform(get(endpoint, run.getId(), attempt.getId())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/runs/{runId}/diagnosis", run.getId())).andExpect(status().isUnauthorized());
        var result = mockMvc.perform(get(endpoint, run.getId(), attempt.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("source", "stderr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lines").value(9))
                .andReturn();
        var content = objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data").path("content").asText();
        org.assertj.core.api.Assertions.assertThat(content).doesNotContain("first line", "secretvalue");
        org.assertj.core.api.Assertions.assertThat(content.lines()).hasSize(8);
    }

    @Test
    void snapshotRejectsStaleCursorsAndExcessiveRecordsWithoutReturningPartialOutput() throws Exception {
        var run = createRun("build", "command", "qwen", true);
        var attempt = createNodeExecution(run.getId(), "build", "command", 1, NodeExecutionStatus.RUNNING);
        Path dir = Files.createDirectories(Path.of(run.getWorkspaceRoot(), ".hgsdlc", "nodes", "build", "attempt-1"));
        Path file = dir.resolve("command.stdout.log");
        String url = "/api/runs/{runId}/nodes/{attempt}/log-snapshot";
        Files.writeString(file, "first line\n");
        mockMvc.perform(get(url, run.getId(), attempt.getId())
                        .header("Authorization", "Bearer " + authToken).param("cursor", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"));
        for (boolean exists : new boolean[]{true, false}) {
            if (!exists) Files.delete(file);
            mockMvc.perform(get(url, run.getId(), attempt.getId())
                            .header("Authorization", "Bearer " + authToken).param("cursor", "123"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("conflict"))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        for (String record : new String[]{"x".repeat(2 * 1024 * 1024 + 1) + "\n", "x".repeat(3 * 1024 * 1024)}) {
            Files.writeString(file, "private first line\n" + record);
            var result = mockMvc.perform(get(url, run.getId(), attempt.getId())
                            .header("Authorization", "Bearer " + authToken))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("validation_error"))
                    .andExpect(jsonPath("$.data").doesNotExist())
                    .andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("private first line", file.toString());
        }
    }

    @Test
    void crashedAgentKeepsReadableMaskedOutputWhenTheLastEventIsCutOff() throws Exception {
        var run = createRun("writer", "ai", "qwen", true);
        var attempt = createNodeExecution(run.getId(), "writer", "ai", 1, NodeExecutionStatus.FAILED);
        Path dir = Files.createDirectories(Path.of(run.getWorkspaceRoot(), ".hgsdlc", "nodes", "writer", "attempt-1"));
        Files.writeString(dir.resolve("agent.stdout.log"), """
                {"type":"agent_message_chunk","data":"before\\n"}
                {"type":"agent_message_chunk","data":{"text":"last output\\npassword=secretvalue""");
        for (String tail : new String[]{"true", "false"}) {
            var response = mockMvc.perform(get("/api/runs/{runId}/nodes/{attempt}/log-snapshot", run.getId(), attempt.getId())
                            .header("Authorization", "Bearer " + authToken).param("tail", tail))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.running").value(false)).andReturn().getResponse();
            String content = objectMapper.readTree(response.getContentAsByteArray()).path("data").path("content").asText();
            assertThat(content).startsWith("before\nlast output\n").contains("[REDACTED:password]")
                    .doesNotContain("secretvalue", "agent_message_chunk");
        }
    }

    @Test
    void nodeResponseMasksSummaryAndErrorWithoutChangingTheStoredAttempt() throws Exception {
        var run = createRun("build", "command", "qwen", true);
        var attempt = createNodeExecution(run.getId(), "build", "command", 1, NodeExecutionStatus.SUCCEEDED);
        attempt.setStepSummaryJson("""
                {"actions":["password='fake value","continued text'","done"],"nested":{"apiToken":"fake-token"}}
                """);
        attempt.setErrorCode("token=fake");
        attempt.setErrorMessage("password=\"fake diagnostic\"");
        nodeExecutionRepository.save(attempt);

        var response = mockMvc.perform(get("/api/runs/{runId}/nodes", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var node = objectMapper.readTree(response).path("data").get(0);
        assertThat(node.toString()).doesNotContain("fake", "continued text", "diagnostic");
        var summary = objectMapper.readTree(node.path("step_summary_json").asText());
        assertThat(summary.path("actions").get(2).asText()).isEqualTo("done");
        assertThat(nodeExecutionRepository.findById(attempt.getId()).orElseThrow().getStepSummaryJson())
                .contains("fake-token");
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
        org.junit.jupiter.api.Assertions.assertEquals(expectedFirstOffset, firstOffset);

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", run.getId(), execution.getId())
                        .header("Authorization", "Bearer " + authToken)
                        .param("offset", String.valueOf(firstOffset)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("?"))
                .andExpect(jsonPath("$.data.offset").value((int) (expectedFirstOffset + tailWithoutNewline.getBytes(StandardCharsets.UTF_8).length)))
                .andExpect(jsonPath("$.data.running").value(true));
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

    @Test
    void diagnosisFindsTheExactFailureBeyondTheLatestHundredEventsAndMasksBothSources() throws Exception {
        var run = createRun("build", "command", "qwen", true);
        var attempt = createNodeExecution(run.getId(), "build", "command", 1, NodeExecutionStatus.FAILED);
        String code = "COMMAND_EXECUTION_FAILED";
        attempt.setErrorCode(code);
        attempt.setErrorMessage("Build stopped: password='fake text'");
        nodeExecutionRepository.save(attempt);
        run.setStatus(RunStatus.FAILED);
        run.setFinishedAt(Instant.now());
        run.setErrorCode(code);
        runRepository.save(run);

        auditEventRepository.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(attempt.getId()).eventType("node_execution_failed")
                .eventTime(Instant.now()).actorType(ActorType.SYSTEM)
                .payloadJson("{\"stderr\":\"Permission denied: password='fake evidence'\"}").build());
        for (int i = 0; i < 101; i++) {
            auditEventRepository.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .eventType("unrelated").eventTime(Instant.now()).actorType(ActorType.SYSTEM).build());
        }

        var body = mockMvc.perform(get("/api/runs/{runId}/diagnosis", run.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.execution").value(attempt.getId().toString()))
                .andExpect(jsonPath("$.data.event").value("node_execution_failed"))
                .andExpect(jsonPath("$.data.retryable").value(false))
                .andReturn().getResponse().getContentAsByteArray();
        var diagnosis = objectMapper.readTree(body).path("data");
        assertThat(diagnosis.path("message").asText()).contains("Build stopped").doesNotContain("fake", "text");
        assertThat(diagnosis.path("evidence").asText()).contains("Permission denied").doesNotContain("fake", "evidence");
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

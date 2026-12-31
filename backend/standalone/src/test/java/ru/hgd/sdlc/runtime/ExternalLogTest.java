package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;

import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalLogTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    @Autowired private ApiKeyCommandUseCase keys;

    private String userKey;
    private String systemKey;

    private UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        projectId = createProject("file:///unused.git").getId();
        loginFresh("admin", "admin");
        var user = userRepository.findByUsername("admin").orElseThrow();
        var scope = java.util.Set.of(projectId.toString());
        var expires = Instant.now().plusSeconds(600);
        userKey = keys.createApiKey("log", expires, scope, "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, user.getId())).plaintext();
        systemKey = keys.createApiKey("ci", expires, scope, "issuer", ApiKeyActor.system()).plaintext();
    }

    private JsonNode log(String key, UUID runId, UUID node, String source, long offset, int statusCode) throws Exception {
        var result = mockMvc.perform(get("/api/external/v1/runs/{runId}/nodes/{nodeExecutionId}/log", runId, node)
                .header("Authorization", "ApiKey " + key).param("offset", Long.toString(offset)).param("source", source))
                .andExpect(status().is(statusCode)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void logsBelongToAnAttemptAndUseTheOriginalByteCursor() throws Exception {
        var run = createRun("build", "command", "codex", true);
        var first = createNodeExecution(run.getId(), "build", "command", 1, NodeExecutionStatus.FAILED);
        var second = createNodeExecution(run.getId(), "build", "command", 2, NodeExecutionStatus.RUNNING);
        Path dir = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/build");
        Files.createDirectories(dir.resolve("attempt-1"));
        Files.createDirectories(dir.resolve("attempt-2"));
        Files.writeString(dir.resolve("attempt-1/command.stdout.log"), "first");
        Files.writeString(dir.resolve("attempt-1/command.stderr.log"), "привет");
        Files.writeString(dir.resolve("attempt-2/command.stdout.log"), "second");
        Files.createFile(dir.resolve("attempt-2/command.stderr.log"));
        assertThat(log(userKey, run.getId(), first.getId(), "stdout", 0, 200).path("content").asText())
                .isEqualTo("first");
        var other = log(userKey, run.getId(), second.getId(), "stdout", 0, 200);
        assertThat(other.path("content").asText()).isEqualTo("second");
        var live = log(userKey, run.getId(), second.getId(), "stderr", 0, 200);
        assertThat(live.path("running").booleanValue()).isTrue();
        assertThat(live.path("content").textValue()).isEmpty();
        var fragment = log(userKey, run.getId(), first.getId(), "stderr", 0, 200);
        assertThat(fragment.path("next_offset").longValue()).isEqualTo(12);
        assertThat(fragment.path("content").asText()).isEqualTo("привет");
        assertThat(fragment.toString()).doesNotContain(run.getWorkspaceRoot(), "worker_id");
        assertThat(log(userKey, run.getId(), first.getId(), "stderr", 12, 200).path("content").asText()).isEmpty();
        log(userKey, run.getId(), first.getId(), "anything", 0, 400);
        log(userKey, run.getId(), first.getId(), "stdout", -1, 400);
        log(userKey, run.getId(), UUID.randomUUID(), "stdout", 0, 404);
        log(systemKey, run.getId(), first.getId(), "stdout", 0, 403);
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

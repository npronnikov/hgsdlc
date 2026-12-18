package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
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
import org.springframework.boot.test.mock.mockito.SpyBean;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ArtifactContentEndpointTest extends RuntimeIntegrationTestBase {
    @Autowired
    private AuditTxService audit;

    @Autowired private ExecutionNodeExecutionRepository executions;

    @SpyBean
    private WorkspacePort workspace;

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
    void returnsArtifactContentWithoutATransactionDuringFileRead() throws Exception {
        RunEntity run = createRun();
        Path artifactFile = createArtifactFile(run, "# Questions\n\n## Q1: What database?\n");
        ArtifactVersionEntity artifact = createArtifact(run.getId(), "questions", artifactFile.toString());
        doAnswer(read -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return read.callRealMethod();
        }).when(workspace).readString(artifactFile, StandardCharsets.UTF_8);

        mockMvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content",
                        run.getId(), artifact.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifact_version_id").value(artifact.getId().toString()))
                .andExpect(jsonPath("$.data.artifact_key").value("questions"))
                .andExpect(jsonPath("$.data.content").value("# Questions\n\n## Q1: What database?\n"));
        verify(workspace).readString(artifactFile, StandardCharsets.UTF_8);
    }

    @Test
    void returns404ForNonExistentArtifact() throws Exception {
        RunEntity run = createRun();
        UUID fakeArtifactId = UUID.randomUUID();

        mockMvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content",
                        run.getId(), fakeArtifactId)
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void returns404ForArtifactFromDifferentRun() throws Exception {
        RunEntity run1 = createRun();
        Path artifactFile = createArtifactFile(run1, "content");
        RunEntity run2 = createRun();
        ArtifactVersionEntity artifact = createArtifact(run1.getId(), "doc", artifactFile.toString());

        mockMvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content",
                        run2.getId(), artifact.getId())
                        .header("Authorization", "Bearer " + authToken))
                .andExpect(status().isNotFound());
    }

    private RunEntity createRun() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("test-flow")
                .flowSnapshotJson("{\"nodes\":[{\"id\":\"node-1\",\"node_kind\":\"command\"}]}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.RUNNING)
                .currentNodeId("node-1")
                .featureRequest("test feature request")
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        return persistOwnedRunFixture(run);
    }

    private ArtifactVersionEntity createArtifact(UUID runId, String artifactKey, String filePath) throws IOException {
        var attempt = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("node-1").nodeKind("command").attemptNo(1).currentLine(true)
                .status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now()).finishedAt(Instant.now()).build());
        byte[] bytes = Files.readAllBytes(Path.of(filePath));
        return audit.recordArtifactVersion(runId, attempt.getId(), "node-1", artifactKey, filePath,
                ArtifactScope.RUN, ArtifactKind.PRODUCED, ChecksumUtil.sha256(bytes), bytes.length);
    }

    private Path createArtifactFile(RunEntity run, String content) throws IOException {
        Path file = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/node-1/attempt-1")
                .resolve(UUID.randomUUID() + ".md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }
}

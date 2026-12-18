package ru.hgd.sdlc.runtime;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/**
 * Regression: literal (non-glob) produced_artifacts paths still work as before —
 * only existence check, no pre-run checksum comparison introduced.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class LiteralProducedArtifactUnchangedTest extends RuntimeIntegrationTestBase {

    @Autowired
    private ExecutionArtifactVersionRepository artifactVersionRepository;

    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void literalArtifactCreatedByCommandIsRecorded() throws Exception {
        var flow = createPublishedFlow("literal-artifact-ok", literalArtifactFlowYaml("literal-artifact-ok"), "create-output");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Generate output");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        Optional<ArtifactVersionEntity> artifact = artifactVersionRepository
                .findByRunIdAndNodeIdAndArtifactKey(runId, "create-output", "output");
        Assertions.assertTrue(artifact.isPresent(), "Expected artifact_versions row with key=output");
        UUID executionId = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "create-output")
                .orElseThrow().getId();
        Assertions.assertEquals(executionId, artifact.orElseThrow().getNodeExecutionId());
        Assertions.assertEquals(executionId.toString(), artifact.orElseThrow().getIdentityKey());
    }

    @Test
    void literalArtifactPreExistingFilePassesExistenceCheck() throws Exception {
        var flow = createPublishedFlow("literal-pre-existing", literalArtifactFlowYaml("literal-pre-existing")
                .replace("echo \"done\" > output.txt", "test -f README.md && cat README.md")
                .replace("path: output.txt", "path: README.md"), "create-output");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Use the existing README");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus(), completed.getErrorMessage());
        var artifact = artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(runId, "create-output", "README").orElseThrow();
        UUID executionId = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "create-output")
                .orElseThrow().getId();
        Assertions.assertEquals(executionId, artifact.getNodeExecutionId());
        Assertions.assertEquals(executionId.toString(), artifact.getIdentityKey());
        String report = java.nio.file.Files.readString(java.nio.file.Path.of(artifact.getPath()));
        Assertions.assertTrue(report.startsWith("# Create Output\n"), report);
        Assertions.assertTrue(report.contains("- run_id: " + runId), report);
        Assertions.assertTrue(report.contains("test -f README.md && cat README.md"), report);
        Assertions.assertTrue(report.contains("```text\n# Runtime integration test"), report);
    }

    private String literalArtifactFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Literal Artifact Flow
                description: command creates a literal (non-glob) produced artifact
                status: published
                start_node_id: create-output

                nodes:
                  - id: create-output
                    title: Create Output
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "done" > output.txt
                    produced_artifacts:
                      - scope: project
                        path: output.txt
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

}

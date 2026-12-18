package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ExpectedMutationsGlobValidationTest extends RuntimeIntegrationTestBase {

    @Autowired
    private ExecutionArtifactVersionRepository artifactVersionRepository;

    private String token;
    private Project project;
    private Path remoteRepo;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void literalExpectedMutationSucceedsWhenFileChanges() throws Exception {
        var flow = createPublishedFlow("literal-mutation-success", literalMutationFlowYaml("literal-mutation-success", true), "mutate-readme");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Update README");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean mutationRecorded = versions.stream().anyMatch((version) ->
                version.getKind() == ArtifactKind.MUTATION
                        && "mutate-readme".equals(version.getNodeId())
                        && "README".equals(version.getArtifactKey())
                        && version.getChecksum() != null);
        Assertions.assertTrue(mutationRecorded, "Expected literal mutation artifact with checksum");
    }

    @Test
    void literalExpectedMutationFailsWhenFileDoesNotChange() throws Exception {
        var flow = createPublishedFlow("literal-mutation-fail", literalMutationFlowYaml("literal-mutation-fail", false), "mutate-readme");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Leave README unchanged");
        wakeOwnedRun(runId);
        var failed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
    }

    @Test
    void dbBackedGlobExpectedMutationIgnoresStaleFilesystemMatches() throws Exception {
        commitFileToRemote("openspec/changes/stale/tasks.md", "# stale\n");

        var flow = createPublishedFlow("db-glob-mutation", dbGlobMutationFlowYaml("db-glob-mutation"), "seed-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Update produced tasks");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean mutationRecorded = versions.stream().anyMatch((version) ->
                version.getKind() == ArtifactKind.MUTATION
                        && "apply-change".equals(version.getNodeId())
                        && "openspec/changes/feature/tasks.md".equals(version.getArtifactKey())
                        && version.getChecksum() != null);
        Assertions.assertTrue(mutationRecorded, "Expected DB-backed glob mutation artifact for produced task file");
    }

    @Test
    void filesystemGlobExpectedMutationSucceedsWhenNewMatchAppears() throws Exception {
        var flow = createPublishedFlow("fs-glob-mutation-success", fsGlobMutationFlowYaml("fs-glob-mutation-success", true), "update-feature");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Create matching feature file");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean mutationRecorded = versions.stream().anyMatch((version) ->
                version.getKind() == ArtifactKind.MUTATION
                        && "update-feature".equals(version.getNodeId())
                        && "features/alpha/requirements.md".equals(version.getArtifactKey())
                        && version.getChecksum() != null);
        Assertions.assertTrue(mutationRecorded, "Expected filesystem glob mutation artifact for the new match");

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasFilesystemGlobAudit = false;
        for (JsonNode event : events) {
            JsonNode payload = event.path("payload");
            if ("node_validation_ignored".equals(event.path("event_type").asText())
                    && "expected_mutation_glob_scan".equals(payload.path("validation_type").asText())
                    && "filesystem".equals(payload.path("resolution_mode").asText())) {
                hasFilesystemGlobAudit = true;
                break;
            }
        }
        Assertions.assertTrue(hasFilesystemGlobAudit, "Expected audit payload for filesystem glob mutation scan");
    }

    @Test
    void filesystemGlobExpectedMutationFailsWhenNoCandidateChanges() throws Exception {
        commitFileToRemote("features/stale/requirements.md", "# stale\n");

        var flow = createPublishedFlow("fs-glob-mutation-fail", fsGlobMutationFlowYaml("fs-glob-mutation-fail", false), "update-feature");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Leave feature files unchanged");
        wakeOwnedRun(runId);
        var failed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
    }

    private String literalMutationFlowYaml(String flowId, boolean mutateFile) {
        String instruction = mutateFile ? "echo \"updated\" >> main/README.md" : "true";
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Literal Mutation Flow
                description: Validate literal expected mutations
                status: published
                start_node_id: mutate-readme
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: mutate-readme
                    title: Mutate README
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      %s
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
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
                """.formatted(flowId, flowId, instruction);
    }

    private String dbGlobMutationFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: DB Glob Mutation Flow
                description: Expected mutation glob resolves through produced artifact records
                status: published
                start_node_id: seed-change
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: seed-change
                    title: Seed Change
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/openspec/changes/feature
                      cat <<'EOF' > main/openspec/changes/feature/tasks.md
                      # Tasks
                      seed
                      EOF
                    produced_artifacts:
                      - scope: project
                        path: openspec/changes/feature/tasks.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: apply-change
                    on_failure:
                      transition: terminal-fail

                  - id: apply-change
                    title: Apply Change
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "updated" >> main/openspec/changes/feature/tasks.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: "openspec/changes/*/tasks.md"
                        node_id: seed-change
                        required: true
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

    private String fsGlobMutationFlowYaml(String flowId, boolean createMatch) {
        String instruction = createMatch
                ? """
                  mkdir -p main/features/alpha
                  echo "# Alpha" > main/features/alpha/requirements.md
                  """
                : "echo \"noop\"";
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: FS Glob Mutation Flow
                description: Expected mutation glob resolves through filesystem scanning
                status: published
                start_node_id: update-feature
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: update-feature
                    title: Update Feature
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                %s
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: "features/*/requirements.md"
                        required: true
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
                """.formatted(flowId, flowId, indentBlock(instruction, 22));
    }

    private String indentBlock(String value, int spaces) {
        String indent = " ".repeat(spaces);
        return value.stripTrailing()
                .lines()
                .map((line) -> indent + line)
                .reduce((left, right) -> left + "\n" + right)
                .orElse(indent);
    }

    private void commitFileToRemote(String relativePath, String content) throws Exception {
        Path cloneDir = tempDir.resolve("temp-clone-" + UUID.randomUUID());
        Files.createDirectories(cloneDir);
        runCmd(tempDir, "git", "clone", remoteRepo.toAbsolutePath().toString(), cloneDir.toAbsolutePath().toString());
        runCmd(cloneDir, "git", "config", "user.email", "runtime-test@example.com");
        runCmd(cloneDir, "git", "config", "user.name", "Runtime Test");
        Path target = cloneDir.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content, StandardCharsets.UTF_8);
        runCmd(cloneDir, "git", "add", ".");
        runCmd(cloneDir, "git", "commit", "-m", "Add stale fixture: " + relativePath);
        runCmd(cloneDir, "git", "push");
    }

    private void runCmd(Path workDir, String... cmd) throws IOException {
        Process process = new ProcessBuilder(cmd)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            int code = process.waitFor();
            if (code != 0) {
                throw new IllegalStateException("Command failed " + Arrays.toString(cmd) + ":\n" + output);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted: " + Arrays.toString(cmd), ex);
        }
    }
}

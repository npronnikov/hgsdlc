package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class GlobArtifactRefDbResolutionTest extends RuntimeIntegrationTestBase {

    private String token;
    private Project project;
    private Path remoteRepo;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        remoteRepo = initGitRemoteRepo();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void globArtifactRefResolvesFromDbWhenNodeIdPresent() throws Exception {
        // Стale file committed to git — without the fix a FS glob would find two files and fail
        commitFileToRemote("openspec/changes/notifications/tasks.md", "# Old notifications tasks\n");

        var flow = createPublishedFlow("glob-db-resolve", dbResolveFlowYaml("glob-db-resolve"), "ai-propose");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "DB artifact ref resolution");
        wakeOwnedRun(runId);
        var result = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, result.getStatus(),
                "DB resolver must ignore the stale notifications/tasks.md and find only alerts/tasks.md");
    }

    @Test
    void globArtifactRefOptionalMissingReturnsNull() throws Exception {
        var flow = createPublishedFlow("glob-db-optional", optionalMissingFlowYaml("glob-db-optional"), "data-gen");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Optional missing artifact ref");
        wakeOwnedRun(runId);
        var result = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, result.getStatus(),
                "required=false with no DB match must not fail the run");
    }

    @Test
    void globArtifactRefRequiredMissingThrows() throws Exception {
        var flow = createPublishedFlow("glob-db-required", requiredMissingFlowYaml("glob-db-required"), "data-gen");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Required missing artifact ref");
        wakeOwnedRun(runId);
        var result = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, result.getStatus(),
                "required=true with no DB match must fail the run");
        Assertions.assertEquals("MISSING_EXECUTION_CONTEXT", result.getErrorCode());
    }

    @Test
    void globArtifactRefFallsBackToFsWhenNoNodeId() throws Exception {
        // Exactly one matching file committed to git — FS fallback finds it
        commitFileToRemote("openspec/changes/alerts/tasks.md", "# Alerts tasks\n");

        var flow = createPublishedFlow("glob-fs-fallback", fsFallbackFlowYaml("glob-fs-fallback"), "data-consumer");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "FS glob fallback");
        wakeOwnedRun(runId);
        var result = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, result.getStatus(),
                "artifact_ref without node_id must fall back to FS glob when exactly one match exists");
    }

    // ── Flow YAML builders ────────────────────────────────────────────────────

    private String dbResolveFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: DB Artifact Ref Resolution Flow
                description: ai-propose creates alert task; ai-apply refs it via DB glob ignoring stale notifications file
                status: published
                start_node_id: ai-propose

                nodes:
                  - id: ai-propose
                    title: AI Propose
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p openspec/changes/alerts && echo "# Alerts tasks" > openspec/changes/alerts/tasks.md
                    produced_artifacts:
                      - scope: project
                        path: "openspec/changes/alerts/tasks.md"
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: ai-apply
                    on_failure:
                      transition: terminal-fail

                  - id: ai-apply
                    title: AI Apply
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: ai-propose
                        path: "openspec/changes/*/tasks.md"
                        scope: project
                        required: true
                    instruction: |
                      echo "applying"
                    produced_artifacts: []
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

    private String optionalMissingFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Optional Missing Artifact Ref Flow
                description: data-gen creates no matching file; data-consumer has required=false — must pass
                status: published
                start_node_id: data-gen

                nodes:
                  - id: data-gen
                    title: Data Gen
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "no matching file created"
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: data-consumer
                    on_failure:
                      transition: terminal-fail

                  - id: data-consumer
                    title: Data Consumer
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: data-gen
                        path: "openspec/changes/*/tasks.md"
                        scope: project
                        required: false
                    instruction: |
                      echo "consuming (or not)"
                    produced_artifacts: []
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

    private String requiredMissingFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Required Missing Artifact Ref Flow
                description: data-gen creates no matching file; data-consumer has required=true — must fail
                status: published
                start_node_id: data-gen

                nodes:
                  - id: data-gen
                    title: Data Gen
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "no matching file created"
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: data-consumer
                    on_failure:
                      transition: terminal-fail

                  - id: data-consumer
                    title: Data Consumer
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: data-gen
                        path: "openspec/changes/*/tasks.md"
                        scope: project
                        required: true
                    instruction: |
                      echo "consuming"
                    produced_artifacts: []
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

    private String fsFallbackFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: FS Glob Fallback Flow
                description: artifact_ref without node_id falls back to FS glob; one file in workspace matches
                status: published
                start_node_id: data-consumer

                nodes:
                  - id: data-consumer
                    title: Data Consumer
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        path: "openspec/changes/*/tasks.md"
                        scope: project
                        required: true
                    instruction: |
                      echo "consuming"
                    produced_artifacts: []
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

    // ── Git helpers ───────────────────────────────────────────────────────────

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
        Process p = new ProcessBuilder(cmd)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            int code = p.waitFor();
            if (code != 0) {
                throw new IllegalStateException("Command failed " + Arrays.toString(cmd) + ":\n" + out);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted: " + Arrays.toString(cmd), ex);
        }
    }
}

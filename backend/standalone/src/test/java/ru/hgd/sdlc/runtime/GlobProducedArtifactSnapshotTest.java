package ru.hgd.sdlc.runtime;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class GlobProducedArtifactSnapshotTest extends RuntimeIntegrationTestBase {

    @Autowired
    private ExecutionArtifactVersionRepository artifactVersionRepository;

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
    void newGlobFileIsRecorded() throws Exception {
        var flow = createPublishedFlow("glob-new-file", newFileFlowYaml("glob-new-file"), "create-feature");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Add calculator feature");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean found = versions.stream().anyMatch(v ->
                v.getArtifactKey().equals("features/calculator/requirements.md")
                        && v.getNodeId().equals("create-feature"));
        Assertions.assertTrue(found, "Expected artifact_versions row with key=features/calculator/requirements.md");
    }

    @Test
    void staleGlobMatchFailsRequired() throws Exception {
        var flow = createPublishedFlow("glob-stale-fail", staleOnlyFlowYaml("glob-stale-fail"), "setup-stale");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Add calculator feature");
        wakeOwnedRun(runId);
        var failed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
    }

    @Test
    void changedGlobFileIsRecorded() throws Exception {
        var flow = createPublishedFlow("glob-changed-file", changedFileFlowYaml("glob-changed-file"), "setup-stale");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Update calculator feature");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean foundModified = versions.stream().anyMatch(v ->
                v.getArtifactKey().equals("features/calculator/requirements.md")
                        && v.getNodeId().equals("modify-feature"));
        Assertions.assertTrue(foundModified, "Expected artifact_versions row for modified glob match");
    }

    @Test
    void multipleNewGlobFilesRecordedSeparately() throws Exception {
        var flow = createPublishedFlow("glob-multi-new", multipleNewFlowYaml("glob-multi-new"), "create-features");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Add multiple features");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        List<String> keys = versions.stream()
                .filter(v -> v.getNodeId().equals("create-features"))
                .map(ArtifactVersionEntity::getArtifactKey)
                .toList();

        Assertions.assertTrue(keys.contains("features/alpha/requirements.md"),
                "Expected artifact key for alpha feature");
        Assertions.assertTrue(keys.contains("features/beta/requirements.md"),
                "Expected artifact key for beta feature");
        Assertions.assertEquals(2, keys.size(), "Expected exactly two separate artifact rows");
    }

    @Test
    void staleGlobMatchPassesIfNotRequired() throws Exception {
        var flow = createPublishedFlow("glob-stale-ok", staleNotRequiredFlowYaml("glob-stale-ok"), "setup-stale");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Optional artifact scenario");
        wakeOwnedRun(runId);
        var completed = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        long countFromDoNothing = versions.stream()
                .filter(v -> v.getNodeId().equals("do-nothing"))
                .count();
        Assertions.assertEquals(0, countFromDoNothing, "Stale-only glob with required=false must not record any artifact_version");
    }

    @Test
    void tooManyGlobMatchesFails() throws Exception {
        var flow = createPublishedFlow("glob-too-many", tooManyMatchesFlowYaml("glob-too-many"), "create-many");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Overflow glob test");
        wakeOwnedRun(runId);
        var failed = waitForRunStatus(runId, java.time.Duration.ofSeconds(30), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("GLOB_RESULT_TOO_LARGE", failed.getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"clarification/spec.md", "*/spec.md"})
    void clarificationDirectoryArtifactIsRecordedAndResolvedByTheNextNode(String path) throws Exception {
        var flow = createPublishedFlow("clarification-artifact", """
                id: clarification-artifact
                version: "1.0"
                canonical_name: clarification-artifact@1.0
                title: Clarification artifact
                start_node_id: write-spec
                failure_node_id: failed
                nodes:
                  - id: write-spec
                    title: Write spec
                    type: command
                    execution_context: []
                    instruction: |
                      dir=.hgsdlc/nodes/write-spec/attempt-1/clarification
                      mkdir -p "$dir"
                      echo 'Flow spec' > "$dir/spec.md"
                    produced_artifacts:
                      - {scope: run, path: "%s", required: true}
                    on_success: {transition: read-spec}
                  - id: read-spec
                    title: Read spec
                    type: command
                    instruction: echo 'Artifact resolved'
                    execution_context:
                      - {type: artifact_ref, node_id: write-spec, scope: run, path: "%s", required: true}
                    on_success: {transition: done}
                  - {id: done, title: Done, type: terminal, execution_context: []}
                  - {id: failed, title: Failed, type: terminal, terminal_status: failed, execution_context: []}
                """.formatted(path, path), "write-spec");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Write the spec");
        wakeOwnedRun(runId);
        var run = waitForRunStatus(runId, java.time.Duration.ofSeconds(15), RunStatus.COMPLETED, RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.COMPLETED, run.getStatus(), run.getErrorMessage());
        Assertions.assertTrue(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId).stream()
                .anyMatch(version -> "write-spec".equals(version.getNodeId())
                        && version.getPath().endsWith("/write-spec/attempt-1/clarification/spec.md")));
    }

    // ── Flow YAML builders ────────────────────────────────────────────────────

    private String newFileFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob New File Flow
                description: command creates a new file that matches the glob
                status: published
                start_node_id: create-feature

                nodes:
                  - id: create-feature
                    title: Create Feature
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features/calculator && echo "# Requirements" > main/features/calculator/requirements.md
                    produced_artifacts:
                      - scope: project
                        path: "features/*/requirements.md"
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

    private String staleOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob Stale Only Flow
                description: setup creates a stale file; main step does nothing — validation must fail
                status: published
                start_node_id: setup-stale

                nodes:
                  - id: setup-stale
                    title: Setup Stale File
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features/old && echo "# Old" > main/features/old/requirements.md
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: main-step
                    on_failure:
                      transition: terminal-fail

                  - id: main-step
                    title: Main Step (does nothing)
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "nothing"
                    produced_artifacts:
                      - scope: project
                        path: "features/*/requirements.md"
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

    private String changedFileFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob Changed File Flow
                description: setup creates existing file; modify step changes it — validation must pass
                status: published
                start_node_id: setup-stale

                nodes:
                  - id: setup-stale
                    title: Setup Existing File
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features/calculator && echo "# Old" > main/features/calculator/requirements.md
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: modify-feature
                    on_failure:
                      transition: terminal-fail

                  - id: modify-feature
                    title: Modify Feature
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "# Updated" > main/features/calculator/requirements.md
                    produced_artifacts:
                      - scope: project
                        path: "features/*/requirements.md"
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

    private String multipleNewFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob Multiple New Files Flow
                description: command creates two files matching the glob — both must be recorded separately
                status: published
                start_node_id: create-features

                nodes:
                  - id: create-features
                    title: Create Features
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features/alpha main/features/beta
                      echo "# Alpha" > main/features/alpha/requirements.md
                      echo "# Beta" > main/features/beta/requirements.md
                    produced_artifacts:
                      - scope: project
                        path: "features/*/requirements.md"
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

    private String staleNotRequiredFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob Stale Not Required Flow
                description: stale file exists, main step does nothing, required=false — must pass silently
                status: published
                start_node_id: setup-stale

                nodes:
                  - id: setup-stale
                    title: Setup Stale File
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features/old && echo "# Old" > main/features/old/requirements.md
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: do-nothing
                    on_failure:
                      transition: terminal-fail

                  - id: do-nothing
                    title: Do Nothing
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "nothing"
                    produced_artifacts:
                      - scope: project
                        path: "features/*/requirements.md"
                        required: false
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

    private String tooManyMatchesFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Glob Too Many Matches Flow
                description: command creates 1025 files matching the glob — must fail with GLOB_RESULT_TOO_LARGE
                status: published
                start_node_id: create-many

                nodes:
                  - id: create-many
                    title: Create Many Files
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      mkdir -p main/features
                      for i in $(seq 1 1025); do echo x > main/features/f_$i.req; done
                    produced_artifacts:
                      - scope: project
                        path: "features/*.req"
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

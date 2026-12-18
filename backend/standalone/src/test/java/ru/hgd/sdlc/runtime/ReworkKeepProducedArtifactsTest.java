package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class ReworkKeepProducedArtifactsTest extends RuntimeIntegrationTestBase {

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository artifactVersionRepository;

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
    void reworkKeepCarriesForwardRunArtifactsAndAllowsUnchangedProjectArtifacts() throws Exception {
        var flow = createPublishedFlow(
                "rework-keep-produced-artifacts",
                reworkKeepProducedArtifactsFlowYaml("rework-keep-produced-artifacts"),
                "propose"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Refine proposal");
        wakeOwnedRun(runId);
        RunEntity waitingGate = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);

        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gate.getId())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", gate.getResourceVersion(),
                                "comment", "Needs another pass",
                                "instruction", "Update only run-scoped proposal summary",
                                "keep_changes", true,
                                "session_policy", "new_session",
                                "reviewed_artifact_version_ids", List.of()
                        ))))
                .andExpect(status().isAccepted());

        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForDifferentGate(runId, gate.getId(), Duration.ofSeconds(15));
        mockMvc.perform(post("/api/gates/{gateId}/approve", secondGate.getId())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", secondGate.getResourceVersion(),
                                "comment", "Looks good",
                                "reviewed_artifact_version_ids", List.of()
                        ))))
                .andExpect(status().isAccepted());

        wakeOwnedRun(runId);
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED);
        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        Path attemptTwoRunArtifact = Path.of(waitingGate.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("propose")
                .resolve("attempt-2")
                .resolve("drafts")
                .resolve("proposal-summary.md");
        String attemptTwoContent = Files.readString(attemptTwoRunArtifact, StandardCharsets.UTF_8);
        Assertions.assertTrue(attemptTwoContent.contains("run-v2"), "Second attempt must update the carried-forward run artifact");

        Path projectArtifact = Path.of(waitingGate.getWorkspaceRoot()).resolve("main").resolve("docs").resolve("proposal.md");
        String projectContent = Files.readString(projectArtifact, StandardCharsets.UTF_8);
        Assertions.assertTrue(projectContent.contains("project-v1"), "Project artifact should remain unchanged during keep rework");

        List<ArtifactVersionEntity> versions = artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
        boolean attemptTwoRunRecorded = versions.stream().anyMatch(version ->
                "propose".equals(version.getNodeId())
                        && "drafts/proposal-summary.md".equals(version.getArtifactKey())
                        && version.getPath().contains("attempt-2"));
        Assertions.assertTrue(attemptTwoRunRecorded, "Run artifact version should point to attempt-2 after keep rework");
    }

    private String reworkKeepProducedArtifactsFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Rework Keep Produced Artifacts
                description: keep rework should carry run artifacts and relax project artifact changes
                status: published
                start_node_id: propose
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: propose
                    title: Propose
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      current_attempt_dir=$(ls -d .hgsdlc/nodes/propose/attempt-* | sort | tail -n 1)
                      attempt_count=$(ls -d .hgsdlc/nodes/propose/attempt-* | wc -l | tr -d ' ')
                      mkdir -p main/docs "$current_attempt_dir/drafts"
                      if [ "$attempt_count" = "1" ]; then
                        echo "project-v1" > main/docs/proposal.md
                        echo "run-v1" > "$current_attempt_dir/drafts/proposal-summary.md"
                      else
                        grep -q "run-v1" "$current_attempt_dir/drafts/proposal-summary.md"
                        echo "run-v2" > "$current_attempt_dir/drafts/proposal-summary.md"
                      fi
                    produced_artifacts:
                      - scope: project
                        path: "docs/*.md"
                        required: true
                      - scope: run
                        path: "drafts/*.md"
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review
                    on_failure:
                      transition: terminal-fail

                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review proposal.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: terminal-done
                    on_rework:
                      transition: propose
                    assignee: TEAM_MEMBER

                  - id: terminal-done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private GateInstanceEntity waitForDifferentGate(UUID runId, UUID gateId, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            List<GateInstanceEntity> gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
            GateInstanceEntity candidate = gates.stream()
                    .filter(gate -> !gate.getId().equals(gateId))
                    .max(Comparator.comparing(GateInstanceEntity::getOpenedAt))
                    .orElse(null);
            if (candidate != null) {
                return candidate;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for a new gate for run " + runId);
    }
}

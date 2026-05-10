package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeGateDecisionServiceTest extends RuntimeIntegrationTestBase {
    private GateDecisionService gateDecisionService;
    private String token;
    private Project project;
    private User flowConfigurator;
    private User techApprover;

    @org.springframework.beans.factory.annotation.Autowired
    void setGateDecisionService(GateDecisionService gateDecisionService) {
        this.gateDecisionService = gateDecisionService;
    }

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepo();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
        flowConfigurator = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .displayName("Flow Configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
        techApprover = User.builder()
                .id(UUID.randomUUID())
                .username("tech-approver")
                .displayName("Tech Approver")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void submitInputExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow("gate-submit-version", humanInputFlowYaml("gate-submit-version"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion() + 1,
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64("# Questions\n\nQ1: answer\n")
                )),
                "Answers"
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void approveExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-approve-version",
                humanApprovalFlowYaml("gate-approve-version", "APPROVE_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(
                gate.getResourceVersion() + 1,
                "Approve",
                List.of()
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.approveGate(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-version",
                humanApprovalFlowYaml("gate-rework-version", "REWORK_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion() + 1,
                "Needs update",
                "Adjust naming",
                true,
                "new_session",
                List.of()
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void submitInputRequiredArtifactMustBeModified() throws Exception {
        var flow = createPublishedFlow("gate-required-input", humanInputFlowYaml("gate-required-input"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path unchangedPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(gate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String unchangedContent = Files.readString(unchangedPath, StandardCharsets.UTF_8);

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64(unchangedContent)
                )),
                "No edits"
        );

        Assertions.assertThrows(
                UnprocessableEntityException.class,
                () -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator)
        );

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after validation"));
        Assertions.assertEquals(GateStatus.FAILED_VALIDATION, updatedGate.getStatus());
    }

    @Test
    void requestReworkDiscardResetsWorkspaceToCheckpoint() throws Exception {
        String marker = "DISCARD_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-discard",
                humanApprovalFlowYaml("gate-rework-discard", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before discard rework");
        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("docs").resolve("generated.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                null,
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertFalse(afterRework.contains(marker), "Discard rework must reset workspace to checkpoint");
        Assertions.assertFalse(Files.exists(untrackedPath), "Discard rework must remove untracked files after reset");
    }

    @Test
    void requestReworkKeepPreservesWorkspaceChanges() throws Exception {
        String marker = "KEEP_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-keep",
                humanApprovalFlowYaml("gate-rework-keep", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before keep rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
    }

    @Test
    void requestReworkForHumanInputKeepIsAllowed() throws Exception {
        String marker = "INPUT_KEEP_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-input-rework-keep",
                humanInputReworkFlowYaml("gate-input-rework-keep", marker),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before keep rework on human_input");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Regenerate questions with better structure",
                true,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals("keep", payload.path("mode").asText());
        Assertions.assertEquals("Regenerate questions with better structure", payload.path("instruction").asText());

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
    }

    @Test
    void requestReworkForHumanInputDiscardResetsToCheckpoint() throws Exception {
        String marker = "INPUT_DISCARD_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-input-rework-discard",
                humanInputReworkFlowYaml("gate-input-rework-discard", marker),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("docs").resolve("human-input.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Regenerate questions from checkpoint",
                false,
                null,
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals("discard", payload.path("mode").asText());
        Assertions.assertFalse(Files.exists(untrackedPath), "Discard rework must remove untracked files after reset");
    }

    @Test
    void requestReworkDiscardIgnoresInvalidSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-discard-ignore-policy",
                humanApprovalFlowYaml("gate-rework-discard-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Discard should ignore policy");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "invalid_policy_value",
                List.of()
        );

        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals("invalid_policy_value", payload.path("session_policy_requested").asText());
        Assertions.assertEquals("new_session", payload.path("session_policy_effective").asText());
    }

    @Test
    void requestReworkSharedModeRejectsInvalidSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-ignore-policy",
                humanApprovalFlowYaml("gate-rework-shared-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Shared mode should ignore policy",
                "shared_run_session"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                "invalid_policy_value",
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkSharedModeAllowsMissingSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-missing-policy",
                humanApprovalFlowYaml("gate-rework-shared-missing-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Shared mode allows missing policy",
                "shared_run_session"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                null,
                List.of()
        );

        Assertions.assertDoesNotThrow(() -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator));
    }

    @Test
    void requestReworkAtStartNodeKeepsFeatureRequestAndStagesReworkInstruction() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-start-node-context",
                humanApprovalFlowYaml("gate-rework-start-node-context", "MARKER"),
                "implement-change"
        );

        String initialFeatureRequest = "Implement and review";
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), initialFeatureRequest);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        String reworkInstruction = "Make exactly five clarification questions";
        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs update",
                reworkInstruction,
                true,
                "new_session",
                List.of()
        );

        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        RunEntity updatedRun = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalStateException("Run not found after rework"));
        Assertions.assertEquals(initialFeatureRequest, updatedRun.getFeatureRequest());

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals(reworkInstruction, payload.path("instruction").asText());
    }

    @Test
    void requestReworkIsolatedKeepRequiresSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-isolated-policy-required",
                humanApprovalFlowYaml("gate-rework-isolated-policy-required", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Policy is required");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                null,
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkRequiresKeepChangesFlag() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-keep-required",
                humanApprovalFlowYaml("gate-rework-keep-required", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "keep_changes is required");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs update",
                "Rework required",
                null,
                "new_session",
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void approveDefaultsToTechApproverWhenAllowedRolesMissing() throws Exception {
        String marker = "DEFAULT_APPROVER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-default-tech-approver-approval",
                humanApprovalFlowYamlWithoutAllowedRoles("gate-default-tech-approver-approval", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        Assertions.assertThrows(
                ForbiddenException.class,
                () -> gateDecisionService.approveGate(gate.getId(), command, flowConfigurator)
        );

        gateDecisionService.approveGate(gate.getId(), command, techApprover);
    }

    @Test
    void submitInputDefaultsToTechApproverWhenAllowedRolesMissing() throws Exception {
        var flow = createPublishedFlow(
                "gate-default-tech-approver-input",
                humanInputFlowYamlWithoutAllowedRoles("gate-default-tech-approver-input"),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path questionsPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(gate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String editedContent = Files.readString(questionsPath, StandardCharsets.UTF_8) + "\nQ2: answer\n";

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64(editedContent)
                )),
                "Answers"
        );

        Assertions.assertThrows(
                ForbiddenException.class,
                () -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator)
        );

        gateDecisionService.submitInput(gate.getId(), command, techApprover);
    }

    private String humanInputFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "prepare questions"
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanApprovalFlowYaml(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Approval Flow
                description: Runtime human approval flow
                status: published
                start_node_id: implement-change
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: review-change
                    on_failure:
                      transition: complete

                  - id: review-change
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review the changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }

    private String humanInputFlowYamlWithoutAllowedRoles(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "prepare questions"
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanInputReworkFlowYaml(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Rework Flow
                description: Runtime human input rework flow
                status: published
                start_node_id: draft-questions
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> README.md
                      echo "prepare questions" > questions.md
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }

    private String humanApprovalFlowYamlWithoutAllowedRoles(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Approval Flow
                description: Runtime human approval flow
                status: published
                start_node_id: implement-change
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: review-change
                    on_failure:
                      transition: complete

                  - id: review-change
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review the changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }
}

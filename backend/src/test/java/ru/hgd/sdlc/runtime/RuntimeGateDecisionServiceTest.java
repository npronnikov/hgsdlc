package ru.hgd.sdlc.runtime;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeGateDecisionServiceTest extends RuntimeIntegrationTestBase {
    @MockBean
    private HookDispatchService hookDispatchService;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder submissionSummaryBuilder;

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.RunStateTxService submissionRunState;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.GateSubmissionValidator submissionValidator;

    private GateDecisionService gateDecisionService;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private String token;
    private Project project;
    private User flowConfigurator;
    private User techApprover;

    @org.springframework.beans.factory.annotation.Autowired
    void setGateDecisionService(GateDecisionService gateDecisionService) {
        this.gateDecisionService = gateDecisionService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setNodeExecutionRepository(ExecutionNodeExecutionRepository nodeExecutionRepository) {
        this.nodeExecutionRepository = nodeExecutionRepository;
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openingGateDispatchesWaitingHookWithCommittedState(boolean input) throws Exception {
        List<String> observed = new CopyOnWriteArrayList<>();
        CountDownLatch hookReceived = new CountDownLatch(1);
        doAnswer(invocation -> {
            UUID runId = invocation.getArgument(0);
            observed.add(jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId));
            observed.add(gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
                    runId, List.of(GateStatus.AWAITING_INPUT, GateStatus.AWAITING_DECISION))
                    .orElseThrow().getStatus().name());
            hookReceived.countDown();
            return null;
        }).when(hookDispatchService).dispatch(any(UUID.class), eq(WebhookEvent.GATE_WAITING));
        String name = "gate-waiting-hook";
        var flow = createPublishedFlow(name,
                input ? humanInputFlowYaml(name) : humanApprovalFlowYaml(name, "WAITING_HOOK"),
                input ? "draft-questions" : "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Wait for human");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        Assertions.assertTrue(hookReceived.await(2, TimeUnit.SECONDS), "Gate waiting webhook was not received");
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_WAITING);
        Assertions.assertEquals(List.of("WAITING_GATE", input ? "AWAITING_INPUT" : "AWAITING_DECISION"), observed);
    }

    @Test
    void submittedInputDispatchesDecisionAfterGateAndTransitionAreSaved() throws Exception {
        var flow = createPublishedFlow("gate-input-hook", humanInputFlowYaml("gate-input-hook"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        List<String> observed = observeDecision(runId, gate.getId());

        gateDecisionService.submitInput(gate.getId(), new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64("Q1: answered\n"))),
                "Answered"), flowConfigurator);

        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_DECIDED);
        Assertions.assertEquals(List.of("RUNNING", "SUBMITTED", "complete"), observed);
    }

    @Test
    void cancelledInputDoesNotPublishDecisionOrOverwriteCancelledGate() throws Exception {
        var flow = createPublishedFlow("input-cancel-race", humanInputFlowYaml("input-cancel-race"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Cancel input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        doAnswer(invocation -> {
            submissionRunState.cancelRun(runId, "reviewer");
            return invocation.callRealMethod();
        }).when(submissionSummaryBuilder).buildGateSubmitStepSummary(any(), any(), any());

        Assertions.assertThrows(ConflictException.class, () -> gateDecisionService.submitInput(gate.getId(),
                inputCommand(gate, "Cancelled answer"), flowConfigurator));

        Assertions.assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(GateStatus.CANCELLED, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
        verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_DECIDED);
    }

    @Test
    void concurrentInputSubmissionsAcceptSameVersionOnlyOnce() throws Exception {
        var flow = createPublishedFlow("input-duplicate-race", humanInputFlowYaml("input-duplicate-race"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Concurrent input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        CountDownLatch firstPrepared = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondPrepared = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger preparations = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            Object validated = invocation.callRealMethod();
            if (preparations.incrementAndGet() == 1) {
                firstPrepared.countDown();
                Assertions.assertTrue(releaseFirst.await(10, TimeUnit.SECONDS));
            } else {
                secondPrepared.countDown();
            }
            return validated;
        }).when(submissionValidator).applyAndValidateHumanInputSubmission(any(), any(), any(), any());
        var first = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "First answer"), flowConfigurator));
        Assertions.assertTrue(firstPrepared.await(10, TimeUnit.SECONDS));
        var second = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            secondStarted.countDown();
            try {
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "Second answer"), flowConfigurator);
                return false;
            } catch (ConflictException expected) {
                return true;
            }
        });
        boolean preparedConcurrently;
        try {
            Assertions.assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
            preparedConcurrently = secondPrepared.await(1, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
        }
        first.get(10, TimeUnit.SECONDS);
        boolean secondRejected = second.get(10, TimeUnit.SECONDS);
        Assertions.assertFalse(preparedConcurrently, "Input workspace writes must be serialized");
        Assertions.assertTrue(secondRejected, "A stale second submission must conflict");
        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_DECIDED);
        Assertions.assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> "gate_input_submitted".equals(event.getEventType())).count());
    }

    private SubmitInputCommand inputCommand(GateInstanceEntity gate, String answer) {
        return new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(answer))), answer);
    }

    private List<String> observeDecision(UUID runId, UUID gateId) {
        List<String> observed = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            RunEntity savedRun = runRepository.findById(runId).orElseThrow();
            observed.add(savedRun.getStatus().name());
            observed.add(gateInstanceRepository.findById(gateId).orElseThrow().getStatus().name());
            observed.add(savedRun.getCurrentNodeId());
            return null;
        }).when(hookDispatchService).dispatch(runId, WebhookEvent.GATE_DECIDED);
        return observed;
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
    void startTakeoverTransitionsRunAndGateAndPushesWorkBranch() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-start",
                humanApprovalFlowYaml("gate-takeover-start", "TAKEOVER_START"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and then take over");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        GateActionResult result = gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over in IDE", "ide"),
                flowConfigurator
        );

        Assertions.assertEquals(RunStatus.HUMAN_TAKEOVER, result.run().getStatus());
        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, updatedGate.getStatus());

        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals(run.getWorkBranch(), payload.path("takeover_branch").asText());
        Assertions.assertEquals("origin", payload.path("takeover_remote_name").asText());
        Assertions.assertFalse(payload.path("takeover_base_head_sha").asText().isBlank());

        String remoteHead = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "ls-remote", "--heads", "origin", run.getWorkBranch())
                .split("\\s+")[0];
        Assertions.assertEquals(payload.path("takeover_base_head_sha").asText(), remoteHead);
    }

    @Test
    void completeTakeoverRejectsUnchangedRemoteHead() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-unchanged-head",
                humanApprovalFlowYaml("gate-takeover-unchanged-head", "TAKEOVER_UNCHANGED"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and then take over");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over in IDE", "ide"),
                flowConfigurator
        );

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.completeTakeover(
                        gate.getId(),
                        new CompleteTakeoverCommand(takeoverGate.getResourceVersion(), "Continue flow", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                        flowConfigurator
                )
        );
    }

    @Test
    void completeTakeoverPreservesRunScopedArtifactsForNextNode() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-preserve-run-artifacts",
                takeoverPreserveRunArtifactsFlowYaml("gate-takeover-preserve-run-artifacts"),
                "write-plan"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Preserve run artifacts after takeover");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        Path runArtifactPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("write-plan")
                .resolve("attempt-1")
                .resolve("implementation-plan.md");
        Assertions.assertTrue(Files.exists(runArtifactPath), "Plan artifact should exist before takeover");

        gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over locally", "local"),
                flowConfigurator
        );

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gateDecisionService.completeTakeover(
                gate.getId(),
                new CompleteTakeoverCommand(takeoverGate.getResourceVersion(), "Continue flow", null, true, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                flowConfigurator
        );

        RunEntity continuedRun = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalStateException("Run not found after takeover completion"));
        Assertions.assertEquals(RunStatus.RUNNING, continuedRun.getStatus());
        Assertions.assertEquals("apply-plan", continuedRun.getCurrentNodeId());
        Assertions.assertTrue(Files.exists(runArtifactPath), "Plan artifact should survive takeover completion");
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
        verify(hookDispatchService, never()).dispatch(runId, WebhookEvent.GATE_DECIDED);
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

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before discard rework");
        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("docs").resolve("generated.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertFalse(afterRework.contains(marker), "Discard rework must reset workspace to checkpoint");
        Assertions.assertFalse(Files.exists(untrackedPath), "Discard rework must remove untracked files after reset");
    }

    @Test
    void requestReworkDiscardMissingPreAttemptLeavesGateOpenAndExecutionWaiting() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-missing-pre-attempt",
                humanApprovalFlowYaml("gate-rework-missing-pre-attempt", "MISSING_PRE_ATTEMPT"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-change")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-change not found"));
        targetExecution.setPreAttemptSha(null);
        targetExecution.setCheckpointRef(null);
        targetExecution.setPreAttemptCreatedAt(null);
        nodeExecutionRepository.save(targetExecution);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "new_session",
                List.of()
        );

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
        Assertions.assertTrue(ex.getMessage().contains("PRE_ATTEMPT_SHA_NOT_FOUND"));

        GateInstanceEntity gateAfter = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_DECISION, gateAfter.getStatus());

        NodeExecutionEntity gateExecutionAfter = nodeExecutionRepository
                .findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new IllegalStateException("Gate execution not found after failed rework"));
        Assertions.assertEquals(NodeExecutionStatus.WAITING_GATE, gateExecutionAfter.getStatus());
    }

    @Test
    void requestReworkDiscardDoesNotMoveWorkBranchOntoHiddenCheckpoint() throws Exception {
        String marker = "DISCARD_BRANCH_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-discard-branch-linearity",
                humanApprovalFlowYaml("gate-rework-discard-branch-linearity", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-change")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-change not found"));
        String checkpointSha = targetExecution.getPreAttemptSha();
        Assertions.assertNotNull(checkpointSha, "Checkpoint SHA should be present before discard rework");

        Path workspaceRoot = Path.of(run.getWorkspaceRoot()).resolve("main");
        requestReworkViaApi(
                gate.getId(),
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false
        );

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        String currentBranch = runGit(workspaceRoot, "rev-parse", "--abbrev-ref", "HEAD");
        Assertions.assertEquals(run.getWorkBranch(), currentBranch);

        GitCommandResult containsResult = runGitAllowingFailure(workspaceRoot, "branch", "--contains", checkpointSha);
        Assertions.assertEquals(0, containsResult.exitCode(), "git branch --contains should succeed");
        Assertions.assertFalse(
                containsResult.output().contains(run.getWorkBranch()),
                "Hidden checkpoint commit must not become part of work branch ancestry after discard rollback"
        );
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

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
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
        List<String> observed = observeDecision(runId, gate.getId());
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_DECIDED);
        Assertions.assertEquals(List.of("RUNNING", "REWORK_REQUESTED", "implement-change"), observed);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
    }

    @Test
    void approveGateCreatesExpectedCommitSubject() throws Exception {
        String marker = "APPROVE_COMMIT_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-commit-subject",
                humanApprovalFlowYaml("gate-approve-commit-subject", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve commit subject");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        List<String> observed = observeDecision(runId, gate.getId());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        verify(hookDispatchService, times(1)).dispatch(runId, WebhookEvent.GATE_DECIDED);
        Assertions.assertEquals(List.of("RUNNING", "APPROVED", "complete"), observed);

        String headSubject = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%s");
        Assertions.assertEquals(
                "hgdlc(approve): gate=" + gate.getId() + " run=" + runId,
                headSubject
        );
    }

    @Test
    void approveGateCommitExcludesHgsdlcButIncludesNormalChanges() throws Exception {
        String marker = "APPROVE_HGSDLC_EXCLUSION_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-hgsdlc-exclusion",
                humanApprovalFlowYaml("gate-approve-hgsdlc-exclusion", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve commit hgsdlc exclusion");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        // Normal changed file already exists (README.md, modified by the implement-change node).
        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        Assertions.assertTrue(Files.exists(readmePath), "README.md should exist as a normal tracked file change");

        // Additionally place a file under .hgsdlc/ to simulate a display-only run artifact.
        Path hgsdlcArtifactPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("review-change")
                .resolve("attempt-1")
                .resolve("summary.md");
        Files.createDirectories(hgsdlcArtifactPath.getParent());
        Files.writeString(hgsdlcArtifactPath, "# Summary\n\nDisplay-only artifact, must never be committed.\n", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(hgsdlcArtifactPath), ".hgsdlc artifact file should exist before approve");

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String committedPaths = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "show", "--name-only", "--pretty=format:", "HEAD");
        List<String> committedFiles = committedPaths.lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();

        Assertions.assertTrue(
                committedFiles.contains("README.md"),
                "Approve commit must include normal changed file README.md, got: " + committedFiles
        );
        Assertions.assertTrue(
                committedFiles.stream().noneMatch(path -> path.startsWith(".hgsdlc/")),
                "Approve commit must NOT include any .hgsdlc/** path (display != commit), got: " + committedFiles
        );

        // The .hgsdlc artifact file must still exist on disk (only excluded from git, not deleted).
        Assertions.assertTrue(Files.exists(hgsdlcArtifactPath), ".hgsdlc artifact should remain on disk after approve commit");
    }

    @Test
    void approveGateWithoutWorkspaceChangesCreatesEmptyCommit() throws Exception {
        var flow = createPublishedFlow(
                "gate-approve-allow-empty",
                humanApprovalNoChangesFlowYaml("gate-approve-allow-empty"),
                "prepare-review"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve without file changes");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        String headBefore = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "rev-parse", "--verify", "HEAD");

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headAfter = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "rev-parse", "--verify", "HEAD");
        Assertions.assertNotEquals(headBefore, headAfter, "Approve should create a commit even with no staged changes");
    }

    @Test
    void approveGateCommitBodyIncludesNormalizedGateComment() throws Exception {
        String marker = "APPROVE_COMMENT_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-comment",
                humanApprovalFlowYaml("gate-approve-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve with comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(
                gate.getResourceVersion(),
                "Line 1\r\nLine 2\rLine 3",
                List.of()
        );
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertTrue(headBody.contains("Gate-Comment:\nLine 1\nLine 2\nLine 3"));
    }

    @Test
    void approveGateCommitBodyIncludesApproverUsername() throws Exception {
        String marker = "APPROVE_USER_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-user",
                humanApprovalFlowYaml("gate-approve-user", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve with approver username");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertTrue(headBody.contains("Approved-By: flow-configurator"));
    }

    @Test
    void approveGateCommitBodySkipsGateCommentWhenCommentIsBlank() throws Exception {
        String marker = "APPROVE_BLANK_COMMENT_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-blank-comment",
                humanApprovalFlowYaml("gate-approve-blank-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve blank comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "   ", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertFalse(headBody.contains("Gate-Comment:"));
    }

    @Test
    void approveGateCommitBodyTruncatesGateCommentToConfiguredLimit() throws Exception {
        String marker = "APPROVE_LONG_COMMENT_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-long-comment",
                humanApprovalFlowYaml("gate-approve-long-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve long comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        String longComment = "X".repeat(1200);
        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), longComment, List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        int blockIndex = headBody.indexOf("Gate-Comment:\n");
        Assertions.assertTrue(blockIndex >= 0, "Gate-Comment block should exist");
        String expectedTrailer = "HGSDLC-Approval-Operation: " + runId + ":" + gate.getId() + ":direct";
        int trailerIndex = headBody.indexOf("\n\n" + expectedTrailer, blockIndex);
        Assertions.assertTrue(trailerIndex > blockIndex, "approval operation trailer should follow the comment");
        String commentValue = headBody.substring(
                blockIndex + "Gate-Comment:\n".length(),
                trailerIndex
        ).trim();
        Assertions.assertEquals(400, commentValue.length());
        Assertions.assertEquals("X".repeat(400), commentValue);
        Assertions.assertTrue(headBody.lines().anyMatch(expectedTrailer::equals));
    }

    @Test
    void discardReworkInvalidatesDownstreamCheckpointAndRecreatesItOnNextPass() throws Exception {
        String markerOne = "CHAIN_ONE_" + UUID.randomUUID().toString().substring(0, 8);
        String markerTwo = "CHAIN_TWO_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-downstream-checkpoint-recreate",
                twoStageApprovalFlowYaml("gate-downstream-checkpoint-recreate", markerOne, markerTwo),
                "implement-one"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Checkpoint invalidate");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity firstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);
        Assertions.assertEquals("review-one", firstGate.getNodeId());

        approveGateViaApi(firstGate.getId(), firstGate.getResourceVersion(), "Approve first gate");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);
        Assertions.assertEquals("review-two", secondGate.getNodeId());

        NodeExecutionEntity firstSecondNodeExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-two not found"));
        String firstCheckpointSha = firstSecondNodeExecution.getPreAttemptSha();
        String firstCheckpointRef = firstSecondNodeExecution.getCheckpointRef();
        Assertions.assertNotNull(firstCheckpointSha, "First checkpoint SHA should be present");
        Assertions.assertNotNull(firstCheckpointRef, "First checkpoint ref should be present");
        String resolvedFirstRefSha = runGit(
                Path.of(waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE).getWorkspaceRoot()).resolve("main"),
                "rev-parse",
                "--verify",
                firstCheckpointRef + "^{commit}"
        );
        Assertions.assertEquals(firstCheckpointSha, resolvedFirstRefSha);

        requestReworkViaApi(
                secondGate.getId(),
                secondGate.getResourceVersion(),
                "Discard to first node",
                "Rework from start",
                false
        );

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        RunEntity returnedRun = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity returnedFirstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);
        Assertions.assertEquals("review-one", returnedFirstGate.getNodeId());

        GitCommandResult ancestryOutput = runGitAllowingFailure(
                Path.of(returnedRun.getWorkspaceRoot()).resolve("main"),
                "branch",
                "--contains",
                firstCheckpointSha
        );
        Assertions.assertEquals(0, ancestryOutput.exitCode(), "git branch --contains should succeed");
        Assertions.assertFalse(
                ancestryOutput.output().contains(returnedRun.getWorkBranch()),
                "Invalidated downstream checkpoint must not become part of work branch ancestry"
        );

        NodeExecutionEntity invalidatedExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-two not found after invalidation"));
        Assertions.assertNull(invalidatedExecution.getPreAttemptSha(), "Downstream checkpoint SHA must be invalidated");
        Assertions.assertNull(invalidatedExecution.getCheckpointRef(), "Downstream checkpoint ref must be invalidated");

        approveGateViaApi(returnedFirstGate.getId(), returnedFirstGate.getResourceVersion(), "Approve second pass");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity returnedSecondGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);
        Assertions.assertEquals("review-two", returnedSecondGate.getNodeId());

        NodeExecutionEntity secondSecondNodeExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Second execution for implement-two not found"));
        Assertions.assertNotNull(secondSecondNodeExecution.getPreAttemptSha(), "Checkpoint should be recreated");
        Assertions.assertNotNull(secondSecondNodeExecution.getCheckpointRef(), "Checkpoint ref should be recreated");
        Assertions.assertNotEquals(
                firstCheckpointSha,
                secondSecondNodeExecution.getPreAttemptSha(),
                "Checkpoint SHA for downstream node must be regenerated after invalidate"
        );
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

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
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

        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("docs").resolve("human-input.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Regenerate questions from checkpoint",
                false,
                "new_session",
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
    void requestReworkDiscardRejectsInvalidSessionPolicy() throws Exception {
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

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkSharedModeRejectsNewSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-ignore-policy",
                humanApprovalFlowYaml("gate-rework-shared-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Shared mode should reject new session policy",
                "shared_run_session"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs rework",
                "Rework required",
                true,
                "new_session",
                List.of()
        );

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );

        Assertions.assertTrue(ex.getMessage().contains(
                "session_policy must be resume_previous_session when ai_session_mode=shared_run_session"
        ));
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
                "Needs rework",
                "Rework required",
                true,
                null,
                List.of()
        );

        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after shared rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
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
    void approveDefaultsToTechApproverAndAllowsPlatformOperatorWhenAllowedRolesMissing() throws Exception {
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
        Assertions.assertDoesNotThrow(() -> gateDecisionService.approveGate(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunViaApi(token, secondProject.getId(), flow.getCanonicalName(), "Implement and review again");
        waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);
        Assertions.assertDoesNotThrow(() -> gateDecisionService.approveGate(
                        secondGate.getId(),
                        new ApproveGateCommand(secondGate.getResourceVersion(), "Approve", List.of()),
                        techApprover
                )
        );
    }

    @Test
    void submitInputDefaultsToTechApproverAndAllowsPlatformOperatorWhenAllowedRolesMissing() throws Exception {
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

        Assertions.assertDoesNotThrow(() -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunViaApi(token, secondProject.getId(), flow.getCanonicalName(), "Collect details again");
        RunEntity secondRun = waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path secondQuestionsPath = Path.of(secondRun.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(secondGate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String secondEditedContent = Files.readString(secondQuestionsPath, StandardCharsets.UTF_8) + "\nQ2: answer\n";
        Assertions.assertDoesNotThrow(() -> gateDecisionService.submitInput(
                        secondGate.getId(),
                        new SubmitInputCommand(
                                secondGate.getResourceVersion(),
                                List.of(new SubmittedArtifact(
                                        "questions",
                                        "questions.md",
                                        "run",
                                        encodeBase64(secondEditedContent)
                                )),
                                "Answers"
                        ),
                        techApprover
                )
        );
    }

    @Test
    void submitInputWritesEditToRealWorkspaceFileWhenNodeProducedIt() throws Exception {
        var flow = createPublishedFlow("gate-real-file", humanInputRealFileFlowYaml("gate-real-file"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        // Команда реально записала questions.md в воркспейс → правка должна уйти именно туда.
        Path realFile = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("questions.md");
        Assertions.assertTrue(Files.exists(realFile), "command should have written the real questions.md");

        String edited = "Q1: my answer\n";
        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(edited))),
                "Answered"
        );

        gateDecisionService.submitInput(gate.getId(), command, flowConfigurator);

        // Правка сохранена в РЕАЛЬНЫЙ файл воркспейса, а не в run-scope staged-манифест.
        Assertions.assertEquals(edited, Files.readString(realFile, StandardCharsets.UTF_8));
    }

    // Вариант флоу, где command реально пишет questions.md в воркспейс (echo > file), а не только
    // объявляет produced_artifact. Для проверки, что human_input submit правит РЕАЛЬНЫЙ файл.
    private String humanInputRealFileFlowYaml(String flowId) {
        return humanInputFlowYaml(flowId).replace("echo \"prepare questions\"", "echo 'Q1?' > questions.md");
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

    private String humanApprovalNoChangesFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Approval No Changes Flow
                description: Runtime human approval flow without workspace changes
                status: published
                start_node_id: prepare-review
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: prepare-review
                    title: Prepare Review
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "ready for review"
                    produced_artifacts: []
                    expected_mutations: []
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
                      transition: prepare-review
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

    private String humanInputFlowYamlWithoutAllowedRoles(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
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

    private String takeoverPreserveRunArtifactsFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Takeover Preserve Run Artifacts Flow
                description: Ensure takeover completion does not delete run-scoped artifacts
                status: published
                start_node_id: write-plan
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: write-plan
                    title: Write Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "plan for takeover" > implementation-plan.md
                    produced_artifacts:
                      - scope: run
                        path: implementation-plan.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review-plan
                    on_failure:
                      transition: complete

                  - id: review-plan
                    title: Review Plan
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review the plan.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: apply-plan
                    on_rework:
                      transition: write-plan
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: apply-plan
                    title: Apply Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: write-plan
                        path: implementation-plan.md
                        scope: run
                        required: true
                        modifiable: false
                        transfer_mode: by_ref
                    instruction: |
                      echo "apply plan"
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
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

    private String twoStageApprovalFlowYaml(String flowId, String markerOne, String markerTwo) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Two Stage Approval Flow
                description: Downstream checkpoint invalidation flow
                status: published
                start_node_id: implement-one
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-one
                    title: Implement One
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
                      transition: review-one
                    on_failure:
                      transition: complete

                  - id: review-one
                    title: Review One
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review first step.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: implement-two
                    on_rework:
                      transition: implement-one
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: implement-two
                    title: Implement Two
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> CHANGELOG.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: CHANGELOG.md
                        required: true
                    on_success:
                      transition: review-two
                    on_failure:
                      transition: complete

                  - id: review-two
                    title: Review Two
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review second step.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-one
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, markerOne, markerTwo);
    }

    private void approveGateViaApi(UUID gateId, long expectedVersion, String comment) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of(
                        "expected_gate_version", expectedVersion,
                        "comment", comment,
                        "reviewed_artifact_version_ids", List.of()
                )
        );
        mockMvc.perform(post("/api/gates/{gateId}/approve", gateId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private void requestReworkViaApi(
            UUID gateId,
            long expectedVersion,
            String comment,
            String instruction,
            boolean keepChanges
    ) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of(
                        "expected_gate_version", expectedVersion,
                        "comment", comment,
                        "instruction", instruction,
                        "keep_changes", keepChanges,
                        "session_policy", "new_session",
                        "reviewed_artifact_version_ids", List.of()
                )
        );
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gateId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private String runGit(Path workDir, String... args) throws IOException, InterruptedException {
        GitCommandResult result = runGitAllowingFailure(workDir, args);
        if (result.exitCode() != 0) {
            throw new IllegalStateException("Git command failed: git " + String.join(" ", args) + "\n" + result.output());
        }
        return result.output();
    }

    private GitCommandResult runGitAllowingFailure(Path workDir, String... args) throws IOException, InterruptedException {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        return new GitCommandResult(exitCode, output.trim());
    }

    private record GitCommandResult(int exitCode, String output) {
    }
}

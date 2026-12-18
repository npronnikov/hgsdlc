package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class GateReviewServiceTest extends RuntimeIntegrationTestBase {
    @Autowired GateReviewService service;
    @SpyBean ExecutionGateInstanceRepository guardedGates;
    @Autowired RunRepositoryRepository repositories;
    @Autowired GateReviewCycleRepository cycles;
    @SpyBean GateReviewSlotRepository slots;
    @Autowired GateReviewCommentRepository comments;
    @Autowired ExecutionNodeExecutionRepository executions;
    @SpyBean GateReviewPolicyService policy;
    @Autowired GateDecisionPolicyService decisions;
    @Autowired RunWorkflowLockService workflowLocks;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired IdempotencyRepository receipts;
    private GateInstanceEntity gate;
    private RunEntity run;
    private User assignee;
    private UUID teamId;
    private NodeExecutionEntity execution;
    private static final String MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";
    private static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"DEV",
              "reviewers":["QA","SA"],"on_rework":{"transition":"work"},"on_approve":{"transition":"done"}},
              {"id":"work","node_kind":"command"},{"id":"done","node_kind":"command"}]}
            """;

    @BeforeEach
    void setup() throws Exception {
        reset(policy, slots, guardedGates);
        resetRuntimeData();
        configureRuntime(tempDir, null);
        teamId = createTeam("start-review").getId();
        var project = createProject("file:///unused", teamId);
        assignee = actor(TeamRole.DEV);
        run = runRepository.save(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("start-review@1.0").flowSnapshotJson(FLOW)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).launchParamsJson(MARKER).status(RunStatus.WAITING_GATE)
                .currentNodeId("approval").featureRequest("review").workspaceRoot(tempDir.toString())
                .createdBy("test").createdAt(Instant.now()).build());
        execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("approval").nodeKind("human_approval").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("DEV").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson(MARKER).openedAt(Instant.now()).build());
    }

    @Test
    void approvePersistsAllPendingSlotsAndOriginalActorPayloadAndFlushedResponseAtomically() throws Exception {
        var command = approve(UUID.randomUUID());
        Instant before = Instant.now();
        var result = service.startReview(gate.getId(), command, assignee);
        var cycle = cycles.findByGateId(gate.getId()).orElseThrow();
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, result.phase());
        assertEquals(gate.getResourceVersion() + 1, result.gateVersion());
        assertEquals(result.gateVersion(), gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion());
        assertEquals(run.getId(), result.runId());
        assertEquals(gate.getId(), result.gateId());
        assertEquals(TeamRole.DEV, result.assigneeRole());
        assertEquals(GateReviewVerdict.APPROVE, cycle.getInitialVerdict());
        assertEquals(assignee.getId(), cycle.getInitiatedByUserId());
        assertEquals(assignee.getUsername(), cycle.getInitiatedByUsername());
        assertFalse(cycle.getStartedAt().isBefore(before));
        assertEquals(new ApproveGateCommand(command.expectedGateVersion(), "initial comment", null),
                objectMapper.readValue(cycle.getInitialDecisionPayloadJson(), ApproveGateCommand.class));
        assertEquals(cycle.getId(), result.cycle().id());
        assertEquals(0, result.cycle().version());
        assertEquals(GateReviewCycleStatus.IN_PROGRESS, result.cycle().status());
        assertNull(result.cycle().completedAt());
        assertEquals(List.of(TeamRole.QA, TeamRole.SA), result.slots().stream().map(GateReviewStateResult.Slot::reviewerRole).toList());
        assertEquals(2, slots.findByCycleId(cycle.getId()).size());
        for (var slot : result.slots()) {
            assertEquals(GateReviewSlotStatus.PENDING, slot.status());
            assertEquals(0, slot.version());
            assertNull(slot.reviewerUserId());
            assertNull(slot.reviewerUsername());
            assertNull(slot.claimedAt());
            assertNull(slot.decidedAt());
            assertNull(slot.decisionComment());
        }
        assertThrows(UnsupportedOperationException.class, () -> result.slots().clear());
        assertEquals(1, receiptCount());
        assertEquals(result, service.startReview(gate.getId(), command, assignee));
        assertUnexecuted();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void reworkStoresExactPoliciesAndOuterVersionWithoutGitRevisitOrDispatch(boolean keep) throws Exception {
        var repositoryRoot = java.nio.file.Files.createDirectories(tempDir.resolve("main"));
        git(repositoryRoot, "init", "-b", "main");
        git(repositoryRoot, "config", "user.name", "Start Review Test");
        git(repositoryRoot, "config", "user.email", "start-review@example.com");
        java.nio.file.Files.writeString(repositoryRoot.resolve("README.md"), "base");
        git(repositoryRoot, "add", "README.md");
        git(repositoryRoot, "commit", "-m", "baseline");
        String headBefore = git(repositoryRoot, "rev-parse", "HEAD");
        java.nio.file.Files.writeString(repositoryRoot.resolve("README.md"), "dirty preserved");
        java.nio.file.Files.writeString(repositoryRoot.resolve("new.txt"), "untracked preserved");
        String statusBefore = git(repositoryRoot, "status", "--porcelain");
        repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .alias("main").repoUrl("file:///unused").targetBranch("main").workBranch("main")
                .baseHeadSha(headBefore.trim()).createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        var rework = new ReworkGateCommand(999L, "nested comment", "fix it", keep, "new_session", List.of(UUID.randomUUID()));
        var command = new StartGateReviewCommand(gate.getResourceVersion(), GateReviewVerdict.REWORK,
                "initial comment", rework, UUID.randomUUID());
        var result = service.startReview(gate.getId(), command, assignee);
        var saved = objectMapper.readValue(result.cycle().initialDecisionPayloadJson(), ReworkGateCommand.class);
        assertEquals(command.expectedGateVersion(), saved.expectedGateVersion());
        assertEquals("initial comment", saved.comment());
        assertEquals("fix it", saved.instruction());
        assertEquals(keep, saved.keepChanges());
        assertEquals("new_session", saved.sessionPolicy());
        assertEquals(rework.reviewedArtifactVersionIds(), saved.reviewedArtifactVersionIds());
        assertEquals(headBefore, git(repositoryRoot, "rev-parse", "HEAD"));
        assertEquals(statusBefore, git(repositoryRoot, "status", "--porcelain"));
        assertEquals("dirty preserved", java.nio.file.Files.readString(repositoryRoot.resolve("README.md")));
        assertEquals("untracked preserved", java.nio.file.Files.readString(repositoryRoot.resolve("new.txt")));
        assertUnexecuted();
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
    }

    @ParameterizedTest
    // Аудитор — глобальная роль, но не оператор платформы: согласование ему недоступно
    @EnumSource(value = GlobalRole.class, names = {"ADMIN", "FLOW_CONFIGURATOR"})
    void operatorOverridesAssigneeRoleWhileExactTeamRoleIsRequired(GlobalRole role) {
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), actor(TeamRole.TEAM_MEMBER)));
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), actor(TeamRole.QA)));
        var operator = User.builder().id(UUID.randomUUID()).username("operator").globalRole(role).enabled(true).build();
        assertEquals(operator.getId(), service.startReview(gate.getId(), approve(UUID.randomUUID()), operator).cycle().initiatedByUserId());
    }

    @Test
    void auditorCannotStartReview() {
        var auditor = User.builder().id(UUID.randomUUID()).username("auditor").globalRole(GlobalRole.AUDITOR).enabled(true).build();
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), auditor));
        assertUnexecuted();
    }

    @Test
    void missingReviewersRejectsWithoutCycleSlotsOrReceipt() {
        setSnapshot(FLOW.replace("\"reviewers\":[\"QA\",\"SA\"],", ""));
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
    }

    @Test
    void actualCatalogRepublishAndGatePayloadCannotReplaceFrozenLaunchReviewers() {
        var live = createPublishedFlow("start-review", """
                id: start-review
                version: '1.0'
                start_node_id: approval
                nodes:
                  - id: approval
                    node_kind: human_approval
                    assignee: DEV
                    reviewers: [QA, SA]
                """, "approval");
        live.setFlowYaml(live.getFlowYaml().replace("[QA, SA]", "[TEAM_MEMBER]"));
        flowVersionRepository.save(live);
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"reviewers\":[\"TEAM_MEMBER\"]}");
        gate = gateInstanceRepository.save(gate);
        var result = service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee);
        assertEquals(List.of(TeamRole.QA, TeamRole.SA), result.slots().stream().map(GateReviewStateResult.Slot::reviewerRole).toList());
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"AWAITING_ASSIGNEE_DECISION"}, mode = EnumSource.Mode.EXCLUDE)
    void wrongPhaseRejectsWithoutOrphans(GateStatus phase) {
        setPhase(phase);
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
    }

    @Test
    void staleVersionRejectsWithoutOrphans() {
        var command = new StartGateReviewCommand(99L, GateReviewVerdict.APPROVE, null, null, UUID.randomUUID());
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), command, assignee));
        assertEmptyStart();
    }

    @Test
    void invalidReworkPoliciesAndMissingOrUnknownTransitionRollbackEverything() {
        for (var rework : List.of(
                new ReworkGateCommand(null, null, "instruction", null, "new_session", null),
                new ReworkGateCommand(null, null, "instruction", true, null, null),
                new ReworkGateCommand(null, null, "instruction", true, "invalid", null),
                new ReworkGateCommand(null, null, "instruction", false, "resume_previous_session", null))) {
            assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), rework(rework), assignee));
            assertEmptyStart();
        }
        var valid = new ReworkGateCommand(null, null, "instruction", false, "new_session", null);
        setSnapshot(FLOW.replace("\"on_rework\":{\"transition\":\"work\"},", ""));
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), rework(valid), assignee));
        assertEmptyStart();
        setSnapshot(FLOW.replace("\"transition\":\"work\"", "\"transition\":\"absent\""));
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), rework(valid), assignee));
        assertEmptyStart();
        setSnapshot(FLOW);
        run.setAiSessionMode(AiSessionMode.SHARED_RUN_SESSION);
        run = runRepository.save(run);
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), rework(valid), assignee));
        assertEmptyStart();
    }

    @Test
    void validResumeRequiresActualPriorAiSession() throws Exception {
        setSnapshot(FLOW.replace("\"id\":\"work\",\"node_kind\":\"command\"", "\"id\":\"work\",\"node_kind\":\"ai\""));
        var resume = new ReworkGateCommand(null, null, "instruction", true, "resume_previous_session", null);
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), rework(resume), assignee));
        assertEmptyStart();
        executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId("work")
                .nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).agentSessionId("prior-session")
                .startedAt(Instant.now()).finishedAt(Instant.now()).build());
        var result = service.startReview(gate.getId(), rework(resume), assignee);
        assertEquals("resume_previous_session", objectMapper.readValue(result.cycle().initialDecisionPayloadJson(), ReworkGateCommand.class).sessionPolicy());
    }

    @Test
    void exactReplayUsesOriginalResponseAfterStateAndActorRoleChangeButChecksCurrentAccess() {
        var command = approve(UUID.randomUUID());
        var original = service.startReview(gate.getId(), command, assignee);
        var cycle = cycles.findByGateId(gate.getId()).orElseThrow();
        cycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        cycle.setCompletedAt(Instant.now());
        cycles.save(cycle);
        setPhase(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
        assignee.setTeamRole(TeamRole.QA);
        assignee.setUsername("renamed");
        assertEquals(original, service.startReview(gate.getId(), command, assignee));
        setPhase(GateStatus.APPROVED);
        run.setCurrentNodeId("done");
        run.setStatus(RunStatus.COMPLETED);
        run = runRepository.save(run);
        assertEquals(original, service.startReview(gate.getId(), command, assignee));
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(),
                new StartGateReviewCommand(command.expectedGateVersion(), GateReviewVerdict.APPROVE, "changed", null, command.clientRequestId()), assignee));
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(),
                new StartGateReviewCommand(100L, GateReviewVerdict.APPROVE, command.comment(), null, command.clientRequestId()), assignee));
        assignee.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), command, assignee));
        assignee.setEnabled(true);
        assignee.setTeamId(createTeam("foreign").getId());
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), command, assignee));
    }

    @Test
    void anotherKeyAfterStartFinalReturnOrTakeoverReturnCannotCreateSecondCycleEvenIfInitialPhaseRestored() {
        var original = service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee);
        for (var phase : List.of(GateStatus.REVIEW_IN_PROGRESS, GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
                GateStatus.TAKEOVER_IN_PROGRESS, GateStatus.AWAITING_ASSIGNEE_DECISION)) {
            setPhase(phase);
            assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        }
        assertEquals(original.cycle().id(), cycles.findByGateId(gate.getId()).orElseThrow().getId());
        assertEquals(2, slots.findByCycleId(original.cycle().id()).size());
        assertEquals(1, receiptCount());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void barrierConcurrentStartDifferentKeysConflictAndSameKeyReplaysOneCompleteCycle(boolean sameKey) throws Exception {
        var first = approve(UUID.randomUUID());
        var second = sameKey ? first : approve(UUID.randomUUID());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            var requests = List.of(first, second).stream().map(command -> executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(10, TimeUnit.SECONDS));
                try { return service.startReview(gate.getId(), command, assignee); }
                catch (ConflictException ex) { return ex; }
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            var a = requests.get(0).get(20, TimeUnit.SECONDS);
            var b = requests.get(1).get(20, TimeUnit.SECONDS);
            if (sameKey) assertEquals(a, b);
            else assertEquals(1, List.of(a, b).stream().filter(ConflictException.class::isInstance).count());
            assertTrue(a instanceof GateReviewStateResult || b instanceof GateReviewStateResult);
        }
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from gate_review_cycles", Integer.class));
        assertEquals(2, jdbcTemplate.queryForObject("select count(*) from gate_review_slots", Integer.class));
        assertEquals(1, receiptCount());
        assertEquals(GateStatus.REVIEW_IN_PROGRESS, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    @Test
    void responseSerializationFailureRollsBackGateCycleAllSlotsAndReceipt() {
        var mapper = new ObjectMapper() {
            @Override public String writeValueAsString(Object value) throws JsonProcessingException {
                if (value instanceof GateReviewStateResult) throw new JsonProcessingException("response failure") {};
                return super.writeValueAsString(value);
            }
        };
        mapper.findAndRegisterModules();
        var boundary = new GateReviewRequestReceiptService(receipts, mapper, transactionManager);
        var json = new ru.hgd.sdlc.application.execution.support.JsonPayloads(objectMapper);
        var failing = new GateReviewService(gateInstanceRepository, cycles, slots, comments,
                policy, decisions, boundary, workflowLocks, objectMapper,
                java.util.Optional.of(org.mockito.Mockito.mock(GateReviewFinalizationService.class)),
                new GateReviewStateResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.auth.port.out.UserRepository.class))),
                new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(json),
                new ru.hgd.sdlc.application.execution.support.GateReviewDiscussionSnapshot(json),
                org.mockito.Mockito.mock(GateReworkInstructionService.class));
        assertThrows(ValidationException.class, () -> failing.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEquals(gate.getResourceVersion(), gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
        assertEmptyStart();
    }

    @Test
    void preexistingImmutableCommentsSurviveStartWithoutAttachmentOrAlteration() {
        var original = comments.save(GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gate.getId())
                .authorUserId(assignee.getId()).authorUsername(assignee.getUsername()).authorRole("DEV")
                .repositoryAlias("main").filePath("a.java").diffSide("HEAD")
                .baseSha("a".repeat(40)).headSha("b".repeat(40)).startLine(1).startColumn(1).endLine(1).endColumn(4)
                .selectedText("old").body("pre-cycle").createdAt(Instant.now()).clientRequestId(UUID.randomUUID()).build());
        original = comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).getFirst();
        service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee);
        var saved = comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).getFirst();
        assertEquals(original.getId(), saved.getId());
        assertNull(saved.getReviewCycleId());
        assertEquals("old", saved.getSelectedText());
        assertEquals("pre-cycle", saved.getBody());
        assertEquals(original.getCreatedAt(), saved.getCreatedAt());
    }

    @Test
    void missingGateAndRunStayNotFoundAndKnownForeignMutationIsForbidden() {
        assertThrows(NotFoundException.class, () -> service.startReview(UUID.randomUUID(), approve(UUID.randomUUID()), assignee));
        var foreign = actor(TeamRole.DEV);
        foreign.setTeamId(createTeam("foreign-start").getId());
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), foreign));
        runRepository.deleteByIdIn(List.of(run.getId()));
        assertThrows(NotFoundException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
    }

    @Test
    void replayRechecksCurrentAccessAfterWaitingForWorkflowLock() throws Exception {
        var command = approve(UUID.randomUUID());
        service.startReview(gate.getId(), command, assignee);
        var entered = new CountDownLatch(1);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            entered.countDown();
            return result;
        }).when(policy).requireMutationAccess(eq(run.getId()), eq(assignee));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var request = workflowLocks.withLock(run.getId(), () -> {
                var submitted = executor.submit(() -> service.startReview(gate.getId(), command, assignee));
                try { assertTrue(entered.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new AssertionError(ex); }
                assignee.setEnabled(false);
                return submitted;
            });
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> request.get(20, TimeUnit.SECONDS));
            assertInstanceOf(ForbiddenException.class, failure.getCause());
        }
        assertEquals(1, receiptCount());
    }

    @Test
    void secondSlotInsertFailureRollsBackFirstSlotCycleAndReceipt() {
        var savedCount = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            if (savedCount.incrementAndGet() == 2) throw new IllegalStateException("second insert failure");
            return invocation.callRealMethod();
        }).when(slots).save(any());
        assertThrows(IllegalStateException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    @Test
    void malformedCommandsAndMissingActorIdentityRejectBeforeAnyPersistence() {
        var key = UUID.randomUUID();
        var nested = new ReworkGateCommand(null, null, null, true, "new_session", null);
        for (var command : List.of(
                new StartGateReviewCommand(null, GateReviewVerdict.APPROVE, null, null, key),
                new StartGateReviewCommand(-1L, GateReviewVerdict.APPROVE, null, null, key),
                new StartGateReviewCommand(0L, null, null, null, key),
                new StartGateReviewCommand(0L, GateReviewVerdict.APPROVE, null, nested, key),
                new StartGateReviewCommand(0L, GateReviewVerdict.REWORK, null, null, key),
                new StartGateReviewCommand(0L, GateReviewVerdict.APPROVE, null, null, null))) {
            assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), command, assignee));
            assertEmptyStart();
        }
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), null, assignee));
        assignee.setId(null);
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), approve(key), assignee));
        assertEmptyStart();
    }

    @Test
    void unavailableCurrentRunOrExecutionCannotStartAndLegacyContractGetsNoFallback() {
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        executions.save(execution);
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
        execution.setStatus(NodeExecutionStatus.WAITING_GATE);
        execution = executions.findById(execution.getId()).orElseThrow();
        execution.setStatus(NodeExecutionStatus.WAITING_GATE);
        executions.save(execution);
        run.setClearedAt(Instant.now());
        run = runRepository.save(run);
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
        run.setClearedAt(null);
        run.setCurrentNodeId("work");
        run = runRepository.save(run);
        assertThrows(ConflictException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
        run.setCurrentNodeId("approval");
        run.setLaunchParamsJson("{}");
        run = runRepository.save(run);
        assertThrows(ValidationException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
    }

    @Test
    void sharedSessionAcceptsOmittedPolicyAndStoresOriginalParameters() throws Exception {
        run.setAiSessionMode(AiSessionMode.SHARED_RUN_SESSION);
        run = runRepository.save(run);
        var result = service.startReview(gate.getId(), rework(new ReworkGateCommand(null, null,
                "shared instruction", false, null, null)), assignee);
        var saved = objectMapper.readValue(result.cycle().initialDecisionPayloadJson(), ReworkGateCommand.class);
        assertNull(saved.sessionPolicy());
        assertFalse(saved.keepChanges());
        assertEquals("shared instruction", saved.instruction());
        assertUnexecuted();
    }

    @Test
    void guardedMutationRechecksActiveActorAfterEntryAccessCheck() {
        ExecutionGateInstanceRepository target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(guardedGates);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            assignee.setEnabled(false);
            return result;
        }).when(target).findByIdForUpdate(eq(gate.getId()));
        assertThrows(ForbiddenException.class, () -> service.startReview(gate.getId(), approve(UUID.randomUUID()), assignee));
        assertEmptyStart();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    private String git(java.nio.file.Path root, String... arguments) throws Exception {
        var command = new java.util.ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output;
    }

    private User actor(TeamRole role) {
        return User.builder().id(UUID.randomUUID()).username(role.name() + UUID.randomUUID()).enabled(true)
                .teamId(teamId).teamRole(role).build();
    }
    private StartGateReviewCommand approve(UUID key) {
        return new StartGateReviewCommand(gate.getResourceVersion(), GateReviewVerdict.APPROVE, "initial comment", null, key);
    }
    private StartGateReviewCommand rework(ReworkGateCommand command) {
        return new StartGateReviewCommand(gate.getResourceVersion(), GateReviewVerdict.REWORK, "initial comment", command, UUID.randomUUID());
    }
    private void setPhase(GateStatus phase) {
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(phase);
        gate = gateInstanceRepository.save(gate);
    }
    private void setSnapshot(String snapshot) {
        run = runRepository.findById(run.getId()).orElseThrow();
        run.setFlowSnapshotJson(snapshot);
        run = runRepository.save(run);
    }
    private int receiptCount() { return jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class); }
    private void assertEmptyStart() {
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from gate_review_slots", Integer.class));
        assertEquals(0, receiptCount());
    }
    private void assertUnexecuted() {
        var saved = runRepository.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, saved.getStatus());
        assertEquals("approval", saved.getCurrentNodeId());
        assertEquals(run.getResourceVersion(), saved.getResourceVersion());
        assertEquals(NodeExecutionStatus.WAITING_GATE, executions.findById(execution.getId()).orElseThrow().getStatus());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from node_executions", Integer.class));
        assertFalse(java.nio.file.Files.exists(tempDir.resolve(".git")));
    }
}

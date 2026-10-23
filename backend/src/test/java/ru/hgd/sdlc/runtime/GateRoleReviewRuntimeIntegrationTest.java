package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleJpaRepository;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real launch/scheduler, HTTP/security, H2 and local Git; no live SCM or external AI. */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class GateRoleReviewRuntimeIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired RunScheduleJpaRepository schedules;
    @Autowired RunScheduleDispatchJob scheduler;
    @Autowired RunCleanupService purge;
    @Autowired RunWorkspaceCleanupService cleanup;
    Project project;
    String operator;
    String assignee;
    String assigneeUsername;
    String qa;
    String sa;
    UUID runId;
    UUID gateId;

    @BeforeEach
    void setup() throws Exception {
        resetRuntimeData();
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remote);
        var team = createTeam("role-review-acceptance");
        project = createProject(remote, team.getId());
        operator = loginAsAdmin();
        assigneeUsername = "po-" + UUID.randomUUID();
        assignee = login(createTeamUser(assigneeUsername, "test", TeamRole.PRODUCT_OWNER, team.getId()).getUsername(), "test");
        qa = login(createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, team.getId()).getUsername(), "test");
        sa = login(createTeamUser("sa-" + UUID.randomUUID(), "test", TeamRole.SA, team.getId()).getUsername(), "test");
    }

    @ParameterizedTest
    @CsvSource({"false,APPROVE", "true,REWORK"})
    void manualAndScheduledUnanimousReviewUsesFrozenRolesAndRecordsSystemFinalActor(
            boolean scheduled, String verdict) throws Exception {
        launch(scheduled, true);
        JsonNode initial = read(assignee, "review");
        assertEquals("PRODUCT_OWNER", initial.path("assignee_role").asText());
        assertTrue(initial.path("cycle").isNull());
        assertTrue(initial.path("permissions").path("can_start_review").asBoolean());
        assertFalse(initial.path("permissions").path("can_review_decide").asBoolean());
        var payload = objectMapper.readTree(gateInstanceRepository.findById(gateId).orElseThrow().getPayloadJson());
        assertEquals(objectMapper.readTree("[\"QA\",\"SA\"]"), payload.path("reviewers"));
        assertFalse(payload.has("assignee_user_id"));
        comment(assignee, null, "before review");
        var before = read(assignee, "review-comments").get(0);
        start(verdict);
        comment(qa, "QA", "QA persisted selection");
        assertEquals(2, read(qa, "review-comments").size());
        decide(qa, "QA", verdict);
        assertEquals("REVIEW_IN_PROGRESS", read(assignee, "review").path("phase").asText());
        decide(sa, "SA", verdict);
        var closed = read(qa, "review");
        assertEquals("APPROVE".equals(verdict) ? "APPROVED" : "REWORK_REQUESTED", closed.path("phase").asText());
        assertEquals("SYSTEM", closed.path("final_decision").path("actor_type").asText());
        assertEquals(verdict, closed.path("final_decision").path("verdict").asText());
        assertEquals(assigneeUsername, closed.path("cycle").path("initiated_by_username").asText());
        assertFalse(closed.path("permissions").path("can_comment").asBoolean());
        assertEquals(before, read(qa, "review-comments").get(0));
        assertEquals(1, transitionCount(gateId));
        if ("REWORK".equals(verdict)) {
            assertTrue(closed.path("final_decision").path("payload").path("instruction").asText().contains("QA persisted selection"));
            assertEquals("keep", closed.path("final_decision").path("payload").path("mode").asText());
            assertEquals("new_session", closed.path("final_decision").path("payload").path("session_policy_effective").asText());
            assertNewGate();
        } else {
            waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
            assertFalse(closed.path("final_decision").path("payload").hasNonNull("instruction"));
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,false"})
    void mixedReviewFinalReworkComposesAllCommentsPreservesPoliciesAndOpensNewGate(
            boolean keep, boolean initialRework) throws Exception {
        launch(false, true);
        comment(assignee, null, "before");
        start(initialRework ? "REWORK" : "APPROVE");
        comment(qa, "QA", "reviewer");
        comment(assignee, null, "during");
        decide(qa, "QA", "REWORK");
        decide(sa, "SA", "APPROVE");
        var returned = read(assignee, "review");
        assertEquals("AWAITING_FINAL_ASSIGNEE_DECISION", returned.path("phase").asText());
        assertFalse(returned.path("permissions").path("can_start_review").asBoolean());
        comment(assignee, null, "after");
        UUID previous = gateId;
        String finalActorName = keep ? "second-po-" + UUID.randomUUID() : "admin";
        String finalActor = keep
                ? login(createTeamUser(finalActorName, "test", TeamRole.PRODUCT_OWNER, project.getTeamId()).getUsername(), "test")
                : operator;
        var body = new LinkedHashMap<String, Object>(Map.of("expected_gate_version", returned.path("gate_version").asLong(),
                "instruction", "final general", "keep_changes", keep, "session_policy", "new_session"));
        postCommand(finalActor, "request-rework", body);
        var finalState = read(qa, "review");
        var finalPayload = finalState.path("final_decision").path("payload");
        assertEquals("HUMAN", finalState.path("final_decision").path("actor_type").asText());
        assertEquals(finalActorName, finalState.path("final_decision").path("actor_id").asText());
        assertEquals(assigneeUsername, finalState.path("cycle").path("initiated_by_username").asText());
        assertEquals(keep ? "keep" : "discard", finalPayload.path("mode").asText());
        assertEquals("new_session", finalPayload.path("session_policy_effective").asText());
        String instruction = finalPayload.path("instruction").asText();
        int index = -1;
        for (String part : List.of("final general", "before", "reviewer", "during", "after")) {
            int next = instruction.indexOf(part, index + 1);
            assertTrue(next > index, instruction);
            index = next;
        }
        assertTrue(instruction.contains("README.md"), instruction);
        assertTrue(instruction.contains("HEAD"), instruction);
        assertTrue(instruction.contains("reviewed change"), instruction);
        var current = assertNewGate();
        assertEquals("AWAITING_ASSIGNEE_DECISION", current.getStatus().name());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from gate_review_cycles where gate_id=?", Integer.class, previous));
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from gate_review_cycles where gate_id=?", Integer.class, current.getId()));
        assertEquals(4, read(qa, "review-comments").size());
        assertEquals(1, transitionCount(previous));
        gateId = current.getId();
        postCommand(assignee, "approve", Map.of("expected_gate_version", current.getResourceVersion()));
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @ParameterizedTest
    @CsvSource({"false,APPROVE", "true,APPROVE", "false,REWORK", "true,REWORK"})
    void directDecisionsNeedNoReviewCycleEvenWhenReviewersAreConfigured(boolean reviewers, String verdict) throws Exception {
        launch(false, reviewers);
        var initial = read(assignee, "review");
        assertEquals(reviewers, initial.path("permissions").path("can_start_review").asBoolean());
        Map<String, Object> body = "APPROVE".equals(verdict)
                ? Map.of("expected_gate_version", initial.path("gate_version").asLong())
                : Map.of("expected_gate_version", initial.path("gate_version").asLong(), "instruction", "direct repair",
                        "keep_changes", true, "session_policy", "new_session");
        postCommand(assignee, "APPROVE".equals(verdict) ? "approve" : "request-rework", body);
        var closed = read(qa, "review");
        assertTrue(closed.path("cycle").isNull());
        assertEquals(verdict, closed.path("final_decision").path("verdict").asText());
        assertEquals("HUMAN", closed.path("final_decision").path("actor_type").asText());
        assertEquals(1, transitionCount(gateId));
    }

    @Test
    void cancelAndWorkspaceCleanupRetainHistoryUntilExplicitPurgeDeletesReviewChildren() throws Exception {
        launch(false, true);
        start("APPROVE");
        var receipt = comment(qa, "QA", "survives cleanup");
        var accepted = read(qa, "review-comments").get(0);
        assertEquals(receipt.path("id"), accepted.path("id"));
        mockMvc.perform(post("/api/runs/{id}/cancel", runId).header("Authorization", "Bearer " + operator))
                .andExpect(status().isOk());
        var cancelled = read(qa, "review");
        assertEquals("CANCELLED", cancelled.path("phase").asText());
        assertFalse(cancelled.path("permissions").path("can_comment").asBoolean());
        Path workspace = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot());
        // Age the test-only H2 fixture through the normal cleanup eligibility inputs.
        Instant old = Instant.now().minus(Duration.ofDays(3650));
        jdbcTemplate.update("update runs set created_at=?, started_at=?, queued_at=?, finished_at=? where id=?", old, old, old, old, runId);
        jdbcTemplate.update("update audit_events set event_time=? where run_id=?", old, runId);
        assertEquals(1, cleanup.cleanupWorkspaces(new CleanupWorkspacesCommand("acceptance")).deletedRunCount());
        assertFalse(Files.exists(workspace.resolve("main/README.md")));
        assertNotNull(runRepository.findById(runId).orElseThrow().getClearedAt());
        assertEquals(accepted, read(qa, "review-comments").get(0));
        assertEquals(cancelled.path("cycle"), read(qa, "review").path("cycle"));
        purge.purgeRunsBefore(new PurgeRunsBeforeCommand(Instant.now(), false, "acceptance"));
        assertTrue(runRepository.findById(runId).isEmpty());
        for (String table : List.of("gate_instances", "gate_review_cycles", "gate_review_slots", "gate_review_comments")) {
            assertEquals(0, jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class), table);
        }
    }

    void launch(boolean scheduled, boolean reviewers) throws Exception {
        var flow = createPublishedFlow("role-acceptance", flowYaml(reviewers), "work");
        if (scheduled) {
            Instant now = Instant.now();
            var schedule = schedules.save(RunScheduleEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                    .flowCanonicalName(flow.getCanonicalName()).targetBranch("main").featureRequest("Scheduled acceptance")
                    .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).publishMode(RunPublishMode.LOCAL)
                    .gateMode(RunGateMode.REQUIRE_ALL_GATES).envJson("{}").debugMode(false)
                    .cronExpr("0 */30 * * * *").timezone("UTC").overlapStrategy(RunScheduleOverlapStrategy.SKIP)
                    .status(RunScheduleStatus.ACTIVE).queueOnePending(false).nextFireAt(now.minusSeconds(30))
                    .createdBy("test").createdAt(now).updatedAt(now).build());
            scheduler.dispatchDueSchedules();
            runId = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow().getId();
        } else {
            runId = createRunViaApi(operator, project.getId(), flow.getCanonicalName(), "Manual acceptance");
        }
        gateId = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION).getId();
    }

    void start(String verdict) throws Exception {
        var body = new LinkedHashMap<String, Object>(Map.of("expected_gate_version", read(assignee, "review").path("gate_version").asLong(),
                "initial_verdict", verdict, "client_request_id", UUID.randomUUID().toString(), "comment", "initial decision"));
        if ("REWORK".equals(verdict)) body.put("rework", Map.of("instruction", "initial repair", "keep_changes", true, "session_policy", "new_session"));
        postCommand(assignee, "start-review", body);
    }

    void decide(String token, String role, String verdict) throws Exception {
        postCommand(token, "review-decision", Map.of("expected_cycle_version", read(token, "review").path("cycle").path("version").asLong(),
                "reviewer_role", role, "verdict", verdict, "client_request_id", UUID.randomUUID().toString()));
    }

    JsonNode comment(String token, String role, String text) throws Exception {
        var run = runRepository.findById(runId).orElseThrow();
        var process = new ProcessBuilder("git", "-C", Path.of(run.getWorkspaceRoot(), "main").toString(), "rev-parse", "HEAD").start();
        String sha = new String(process.getInputStream().readAllBytes()).trim();
        assertEquals(0, process.waitFor());
        var body = new LinkedHashMap<String, Object>(Map.of("repository_alias", "main", "file_path", "README.md", "diff_side", "HEAD",
                "base_sha", sha, "head_sha", sha, "range", Map.of("start_line", 2, "start_column", 1, "end_line", 2, "end_column", 16),
                "selected_text", "reviewed change", "body", text, "client_request_id", UUID.randomUUID().toString()));
        if (role != null) {
            body.put("reviewer_role", role);
            for (var slot : read(token, "review").path("slots")) if (role.equals(slot.path("reviewer_role").asText())) body.put("expected_slot_version", slot.path("version").asLong());
        }
        return postCommand(token, "review-comments", body);
    }

    JsonNode postCommand(String token, String action, Map<String, Object> body) throws Exception {
        var request = post("/api/runtime/gates/{id}/" + action, gateId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (!body.containsKey("client_request_id")) request.header("Idempotency-Key", UUID.randomUUID().toString());
        return objectMapper.readTree(mockMvc.perform(request).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).path("data");
    }

    JsonNode read(String token, String action) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/api/runtime/gates/{id}/" + action, gateId)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).path("data");
    }

    GateInstanceEntity assertNewGate() {
        var next = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        assertNotEquals(gateId, next.getId());
        assertEquals(2, gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).size());
        return next;
    }

    int transitionCount(UUID id) {
        return jdbcTemplate.queryForObject("select count(*) from audit_events where run_id=? and gate_id=? and event_type='transition_applied'",
                Integer.class, runId, id);
    }

    String flowYaml(boolean reviewers) {
        return """
                id: role-acceptance
                version: "1.0"
                canonical_name: role-acceptance@1.0
                title: Role acceptance
                description: Real local lifecycle
                status: published
                start_node_id: work
                nodes:
                  - id: work
                    title: Work
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: echo "reviewed change" >> main/README.md
                    on_success: {transition: approval}
                    on_failure: {transition: done}
                  - id: approval
                    title: Approval
                    type: human_approval
                    execution_context: []
                    assignee: PRODUCT_OWNER
                    %s
                    on_approve: {transition: done}
                    on_rework: {transition: work}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(reviewers ? "reviewers: [QA, SA]" : "");
    }
}

package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.concurrent.atomic.AtomicReference;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ActivityDecisionBodyAdviceTest {

    private final MockHttpServletRequest request = new MockHttpServletRequest();

    // Через настоящий конвейер: аргумент читается конвертером, advice получает обёртку тела,
    // а не ServletServerHttpRequest — поэтому запрос ищется в контексте фреймворка.
    @Test
    void adviceSeesTheRequestWhenTheBodyIsReadByTheConverter() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Decisions())
                .setControllerAdvice(new ActivityDecisionBodyAdvice(
                        new ActivityEntityChanges(org.mockito.Mockito.mock(ActivityEntityProjection.class))))
                .addInterceptors(new HandlerInterceptor() {
                    @Override
                    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                        seen.set(ActivityRequestDetails.snapshot(req));
                    }
                })
                .build();

        mvc.perform(MockMvcRequestBuilders
                        .post("/api/runtime/gates/gate-1/review-decision")
                        .contentType("application/json")
                        .content("{\"verdict\":\"APPROVE\",\"comment\":\"Ship it\",\"reviewerRole\":\"QA\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsExactlyInAnyOrderEntriesOf(
                Map.of("decision", "APPROVE", "comment", "Ship it", "reviewer_role", "QA"));
    }

    @Test
    void cancelCommentIsSeenWhenTheBodyIsReadByTheConverter() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Runs())
                .setControllerAdvice(new ActivityDecisionBodyAdvice(
                        new ActivityEntityChanges(org.mockito.Mockito.mock(ActivityEntityProjection.class))))
                .addInterceptors(new HandlerInterceptor() {
                    @Override
                    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                        seen.set(ActivityRequestDetails.snapshot(req));
                    }
                })
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/runs/run-1/cancel")
                        .contentType("application/json")
                        .content("{\"comment\":\"wrong branch\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsExactly(Map.entry("comment", "wrong branch"));
    }

    public record ReviewDecision(String verdict, String comment, String reviewerRole) {
    }

    @RestController
    @RequestMapping("/api/runs/{runId}")
    public static class Runs {

        @PostMapping("/cancel")
        public Map<String, String> cancel(@RequestBody(required = false) Cancel body) {
            return Map.of("ok", "true");
        }
    }

    @RestController
    @RequestMapping("/api/runtime/gates/{gateId}")
    public static class Decisions {

        @PostMapping("/review-decision")
        public Map<String, String> decide(@RequestBody ReviewDecision body) {
            return Map.of("ok", "true");
        }
    }

    @Test
    void gateDecisionCarriesVerdictCommentAndReviewerRole() {
        route("/api/runtime/gates/{gateId}/review-decision");

        ActivityDecisionBodyAdvice.capture(request, new Decision("APPROVE", "Ship it", "QA"));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(
                Map.of("decision", "APPROVE", "comment", "Ship it", "reviewer_role", "QA"));
    }

    @Test
    void startReviewReadsTheVerdictAndTheReworkInstruction() {
        route("/api/runtime/gates/{gateId}/start-review");

        ActivityDecisionBodyAdvice.capture(request, new Start("REWORK", "needs work", new Rework("fix tests")));

        assertThat(ActivityRequestDetails.snapshot(request)).containsEntry("decision", "REWORK")
                .containsEntry("comment", "needs work").containsEntry("instruction_present", true);
    }

    @Test
    void approveWithoutVerdictFieldIsNamedByTheRoute() {
        route("/api/gates/{gateId}/approve");

        ActivityDecisionBodyAdvice.capture(request, new Approve("   "));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactly(Map.entry("decision", "APPROVE"));
    }

    @Test
    void publicationDecisionIsNamedByTheRouteAndKeepsTheReason() {
        route("/api/publications/skills/{skillId}/versions/{version}/reject");

        ActivityDecisionBodyAdvice.capture(request, new Reject("outdated"));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(
                Map.of("decision", "reject", "comment", "outdated"));
    }

    @Test
    void workerCommandNamesTheWorkerAndItsIncarnations() {
        request.setMethod("POST");
        UUID incarnation = UUID.fromString("55555555-5555-5555-5555-555555555555");
        UUID predecessor = UUID.fromString("66666666-6666-6666-6666-666666666666");
        route("/api/runtime/server-state/workers/recovery/confirm");

        ActivityDecisionBodyAdvice.capture(request, new Confirm("worker-7", incarnation, predecessor, "disk replaced"));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "worker_id", "worker-7", "incarnation_id", incarnation.toString(),
                "predecessor_incarnation_id", predecessor.toString(), "comment", "disk replaced"));
    }

    @Test
    void drainAndShutdownCarryTheWorkerWithoutAnOptionalComment() {
        request.setMethod("POST");
        UUID incarnation = UUID.fromString("55555555-5555-5555-5555-555555555555");
        route("/api/runtime/server-state/workers/drain");

        ActivityDecisionBodyAdvice.capture(request, new Drain("worker-7", incarnation));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "worker_id", "worker-7", "incarnation_id", incarnation.toString()));
    }

    @Test
    void readOfACommandRouteIsNotACommand() {
        request.setMethod("GET");
        route("/api/runtime/server-state/workers/drain");

        ActivityDecisionBodyAdvice.capture(request, new Drain("worker-7", null));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    record Drain(String workerId, UUID incarnationId) {
    }

    record Confirm(String workerId, UUID incarnationId, UUID predecessorIncarnationId, String comment) {
    }

    @Test
    void unrelatedRoutesAndGateCommentsAreNotTouched() {
        route("/api/projects");
        ActivityDecisionBodyAdvice.capture(request, new Approve("a project comment"));
        route("/api/runtime/gates/{gateId}/review-comments");
        ActivityDecisionBodyAdvice.capture(request, new Approve("a review comment text"));
        // возобновление запуска того же вида — а комментария отмены в его теле нет
        route("/api/runs/{runId}/resume");
        ActivityDecisionBodyAdvice.capture(request, new Cancel("a resume comment"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    @Test
    void runCancelKeepsOnlyTheComment() {
        route("/api/runs/{runId}/cancel");

        ActivityDecisionBodyAdvice.capture(request, new Cancel("  wrong branch, password=hunter2  "));

        // как есть: маскировка и усечение — у журнала
        assertThat(ActivityRequestDetails.snapshot(request)).containsExactly(
                Map.entry("comment", "  wrong branch, password=hunter2  "));
    }

    @Test
    void runCancelWithoutCommentLeavesNothing() {
        route("/api/runs/{runId}/cancel");

        ActivityDecisionBodyAdvice.capture(request, new Cancel("   "));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    @Test
    void catalogueSaveCarriesParametersOfTheEntryButNotItsContent() {
        route("/api/flows/{flowId}/save");
        ActivityDecisionBodyAdvice.capture(request, new FlowSave(
                "flow-to-pr", "deprecated", "GIT_FLOW", "HIGH", "PROJECT", true, false, "2.9.0", "name: flow-to-pr\nsteps: []"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of(
                "name", "flow-to-pr", "lifecycle_status", "deprecated", "flow_kind", "GIT_FLOW", "risk_level", "HIGH",
                "scope", "PROJECT", "publish", true, "release", false, "base_version", "2.9.0"));

    }

    @Test
    void skillSaveCountsFilesWithoutTheirText() {
        route("/api/skills/{skillId}/save");
        ActivityDecisionBodyAdvice.capture(request, new SkillSave("review", List.of("SKILL.md"), "# secret recipe"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("name", "review", "files_number", 1));
    }

    record Cancel(String comment) {
    }

    record FlowSave(String name, String lifecycleStatus, String flowKind, String riskLevel, String scope,
                    Boolean publish, Boolean release, String baseVersion, String flowYaml) {
    }

    record SkillSave(String name, List<String> files, String skillMarkdown) {
    }

    private void route(String pattern) {
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
    }

    record Decision(String verdict, String comment, String reviewerRole) {
    }

    record Start(String initialVerdict, String comment, Rework rework) {
    }

    record Rework(String instruction) {
    }

    record Approve(String comment) {
    }

    record Reject(String reason) {
    }

    // Тело уточнения агент читает как JsonNode, а не как запись: число ответов считается по нему.
    @Test
    void clarificationAnswersAreCountedWhenTheControllerReadsTheBodyAsJsonNode() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Clarification())
                .setControllerAdvice(new ActivityDecisionBodyAdvice(mock(ActivityEntityChanges.class)))
                .addInterceptors(new HandlerInterceptor() {
                    @Override
                    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                        seen.set(ActivityRequestDetails.snapshot(req));
                    }
                })
                .build();

        mvc.perform(MockMvcRequestBuilders
                        .post("/api/gates/gate-1/answer-clarification")
                        .contentType("application/json")
                        .content("{\"expected_gate_version\":3,\"request_id\":\"r1\",\"answers\":{\"q1\":\"a\",\"q2\":\"b\"}}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsEntry("decision", "CLARIFICATION_ANSWERED").containsEntry("answers_number", 2);
    }

    @RestController
    public static class Clarification {
        @PostMapping("/api/gates/{gateId}/answer-clarification")
        public Map<String, String> answer(@RequestBody com.fasterxml.jackson.databind.JsonNode body) {
            return Map.of("ok", "true");
        }
    }

    @Test
    void takeoverContinueCarriesTheCompletionMode() {
        route("/api/gates/{gateId}/takeover/continue");

        ActivityDecisionBodyAdvice.capture(request, new TakeoverContinue("finish the fix", "APPROVE"));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "decision", "TAKEOVER_CONTINUE", "comment", "finish the fix", "completion_mode", "APPROVE"));
    }

    record TakeoverContinue(String comment, String completionMode) {
    }
}

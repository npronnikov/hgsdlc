package ru.hgd.sdlc.adapters.rest.useractivity;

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

    public record ReviewDecision(String verdict, String comment, String reviewerRole) {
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
    void unrelatedRoutesAndGateCommentsAreNotTouched() {
        route("/api/projects");
        ActivityDecisionBodyAdvice.capture(request, new Approve("a project comment"));
        route("/api/runtime/gates/{gateId}/review-comments");
        ActivityDecisionBodyAdvice.capture(request, new Approve("a review comment text"));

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

    @Test
    void legacyCatalogueDecisionIsNamedByTheRoute() {
        route("/api/skills/{skillId}/versions/{version}/approve");

        ActivityDecisionBodyAdvice.capture(request, "no body");

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("decision", "APPROVE", "kind", "skill"));
    }

    record TakeoverContinue(String comment, String completionMode) {
    }
}

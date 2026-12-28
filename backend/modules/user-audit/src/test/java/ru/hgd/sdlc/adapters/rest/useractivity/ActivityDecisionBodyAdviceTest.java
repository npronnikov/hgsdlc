package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.core.MethodParameter;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Совет читает из тела только идентификаторы, числа, логические значения и слова закрытых словарей:
 * комментарии, причины, роли согласующих, режимы завершения, имена и тексты журнал не читает.
 * Идентификаторы и режимы тела он запоминает по общему правилу {@link ActivityRequestFacts}
 * и только для контроллера журнала.
 */
class ActivityDecisionBodyAdviceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final MockHttpServletRequest request = new MockHttpServletRequest();

    // Через настоящий конвейер: аргумент читается конвертером, advice получает обёртку тела,
    // а не ServletServerHttpRequest — поэтому запрос ищется в контексте фреймворка.
    @Test
    void adviceSeesTheRequestWhenTheBodyIsReadByTheConverter() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Decisions())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                .addInterceptors(snapshotting(seen))
                .build();

        mvc.perform(MockMvcRequestBuilders
                        .post("/api/runtime/gates/gate-1/review-decision")
                        .contentType("application/json")
                        .content("{\"verdict\":\"APPROVE\",\"comment\":\"Ship it\",\"reviewerRole\":\"QA\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsExactlyInAnyOrderEntriesOf(Map.of("decision", "APPROVE"));
    }

    @Test
    void gateDecisionKeepsTheVerdictOfTheClosedVocabularyOnly() {
        route("/api/runtime/gates/{gateId}/review-decision");

        ActivityDecisionBodyAdvice.capture(request, new Decision("APPROVE", "Ship it", "QA"));
        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(Map.of("decision", "APPROVE"));

    }

    @Test
    void gateVerdictOutsideTheVocabularyIsNotADecisionFact() {
        route("/api/runtime/gates/{gateId}/review-decision");

        ActivityDecisionBodyAdvice.capture(request, new Decision("ship it now", "comment", "QA"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    @Test
    void startReviewReadsTheVerdictAndTheReworkInstruction() {
        route("/api/runtime/gates/{gateId}/start-review");

        ActivityDecisionBodyAdvice.capture(request, new Start("REWORK", "needs work", new Rework("fix tests")));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactlyInAnyOrderEntriesOf(
                Map.of("decision", "REWORK", "instruction_present", true));
    }

    @Test
    void approveWithoutVerdictFieldIsNamedByTheRoute() {
        route("/api/gates/{gateId}/approve");

        ActivityDecisionBodyAdvice.capture(request, new Approve("   "));

        assertThat(ActivityRequestDetails.snapshot(request)).containsExactly(Map.entry("decision", "APPROVE"));
    }

    /** Маршруты вне списка: комментарий, причина и роль из тела в событие не попадают. */
    @Test
    void routesOutsideTheListKeepNoTextOfTheBody() {
        route("/api/projects");
        ActivityDecisionBodyAdvice.capture(request, new Rename("a project comment", "new-name"));
        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();

        route("/api/runs/{runId}/resume");
        ActivityDecisionBodyAdvice.capture(request, new Cancel("a resume comment"));
        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();

        route("/api/publications/{requestId}/approve");
        ActivityDecisionBodyAdvice.capture(request, new Rejection("not ready", "comment"));
        assertThat(ActivityRequestDetails.snapshot(request)).containsExactly(Map.entry("decision", "approve"));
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
                "predecessor_incarnation_id", predecessor.toString()));
    }

    @Test
    void readOfACommandRouteIsNotACommand() {
        request.setMethod("GET");
        route("/api/runtime/server-state/workers/drain");

        ActivityDecisionBodyAdvice.capture(request, new Drain("worker-7", null));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    /** Сохранение записи каталога: перечисления — из закрытых словарей, имя и уровень риска — не читаются. */
    @Test
    void catalogueSaveCarriesOnlyEnumerationsFlagsAndTheVersion() {
        route("/api/flows/{flowId}/save");
        ActivityDecisionBodyAdvice.capture(request, new FlowSave(
                "flow-to-pr", "DEPRECATED", "full-cycle", "HIGH", "project", true, false, "2.9.0", "name: flow-to-pr\nsteps: []"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of(
                "lifecycle_status", "deprecated", "flow_kind", "full-cycle",
                "scope", "project", "publish", true, "release", false, "base_version", "2.9.0"));
    }

    @Test
    void skillSaveCountsFilesAndDropsItsKindAndName() {
        route("/api/skills/{skillId}/save");
        ActivityDecisionBodyAdvice.capture(request, new SkillSave("review", List.of("SKILL.md"), "# secret recipe"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("files_number", 1));
    }

    @Test
    void catalogueSaveDropsWordsOutsideTheVocabularies() {
        route("/api/flows/{flowId}/save");

        ActivityDecisionBodyAdvice.capture(request, new FlowSave("n", "whenever", "code", "HIGH", "project", true, false,
                "built yesterday", "yaml"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of(
                "flow_kind", "code", "scope", "project", "publish", true, "release", false));
    }

    @Test
    void assistantQuestionKeepsTheScreenAndItsObjectsButNotTheMessage() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantChat())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                .addInterceptors(snapshotting(seen))
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/assistant/conversations/conv-1/chat/stream")
                        .contentType("application/json")
                        .content("{\"message\":\"canary question\",\"ui\":{\"screen\":\"RUN_CONSOLE\",\"mode\":\"edit\"},"
                                + "\"entity_ids\":[{\"type\":\"RUN\",\"id\":\"r-1\"},{\"type\":\"GATE\",\"id\":\"g-1\"},"
                                + "{\"type\":\"BAD TYPE\",\"id\":\"g-2\"},{\"type\":\"FLOW\",\"id\":\"flow with spaces\"}],"
                                + "\"changes\":[{\"currentYaml\":\"canary-yaml\"}],\"model\":\"model-x\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsEntry("screen", "RUN_CONSOLE")
                .containsEntry("entity_ids", List.of("RUN:r-1", "GATE:g-1"))
                .containsEntry("entity_types", List.of("RUN", "GATE"))
                .containsEntry("message_chars", 15).containsEntry("changes_number", 1);
        // вопрос, черновик редактора, режим интерфейса и модель — содержимое
        assertThat(String.valueOf(seen.get())).doesNotContain("canary question").doesNotContain("canary-yaml")
                .doesNotContain("flow with spaces").doesNotContain("model-x").doesNotContain("\"edit\"");
        assertThat(seen.get()).doesNotContainKeys("ui_mode", "model");
    }

    @Test
    void assistantQuestionWithoutUiAndEntitiesCarriesSizesOnly() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantChat())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                .addInterceptors(snapshotting(seen))
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/assistant/conversations/conv-1/chat")
                        .contentType("application/json").content("{\"message\":\"hi\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).isEqualTo(Map.of("message_chars", 2));
    }

    // Тело уточнения агент читает как JsonNode, а не как запись: число ответов считается по нему.
    @Test
    void clarificationAnswersAreCountedWhenTheControllerReadsTheBodyAsJsonNode() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Clarifications())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                .addInterceptors(snapshotting(seen))
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/gates/gate-1/answer-clarification")
                        .contentType("application/json")
                        .content("{\"answers\":{\"a\":1},\"comment\":\"free text\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsExactlyInAnyOrderEntriesOf(
                Map.of("decision", "CLARIFICATION_ANSWERED", "answers_number", 1));
    }

    // ---------- направление операции и решение ассистента — из тела, состояние журнал не читает ----------

    @Test
    void launchProfileSaveCarriesTheVersionItSavesFrom() {
        request.setMethod("PUT");
        route("/api/projects/{projectId}/launch-profiles");

        // сохранение, называющее версию, от которой сохраняют, — изменение; имя профиля совет не читает
        ActivityDecisionBodyAdvice.capture(request, Map.of("expected_resource_version", 3, "name", "night build"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("expected_resource_version", 3));
    }

    @Test
    void launchProfileSaveWithoutAVersionCarriesNoFact() {
        request.setMethod("PUT");
        route("/api/projects/{projectId}/launch-profiles");

        // сохранение без версии — создание
        ActivityDecisionBodyAdvice.capture(request, Map.of("name", "night build"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    @Test
    void productOwnerAccessDirectionIsTakenFromTheBody() {
        request.setMethod("PUT");
        route("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access");

        ActivityDecisionBodyAdvice.capture(request,
                Map.of("shared_with_product_owner", true, "product_owner_repository_alias", "origin"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("shared_with_product_owner", true));
    }

    @Test
    void mcpServerOfPlatformSettingsCarriesTheEnabledFlagOfTheBody() {
        request.setMethod("PATCH");
        route("/api/settings/mcp-servers/{id}/enabled");

        ActivityDecisionBodyAdvice.capture(request, JSON.valueToTree(Map.of("enabled", true)));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("enabled", true));
    }

    /** Поле направления читается и из словаря: значение — как его прислал клиент, прочие поля тела не читаются. */
    @Test
    void directionFieldIsReadFromAMapAndNothingElseIsRead() {
        request.setMethod("PATCH");
        route("/api/projects/{projectId}/mcp-servers/{id}/enabled");

        ActivityDecisionBodyAdvice.capture(request, Map.of("enabled", true, "config", "CANARY-CONFIG"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEqualTo(Map.of("enabled", true));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"accept|accept", "DECLINE|decline", "defer|-", "later please|-"})
    void assistantDecisionIsReadFromTheClosedVocabulary(String action, String expected) {
        request.setMethod("POST");
        route("/api/assistant/proposals/{id}/decide");

        ActivityDecisionBodyAdvice.capture(request, Map.of("action", " " + action + " "));

        assertThat(ActivityRequestDetails.snapshot(request))
                .isEqualTo("-".equals(expected) ? Map.of() : Map.of("decision", expected));
    }

    @Test
    void routesOutsideTheApiAreNotTouched() {
        request.setMethod("POST");
        route("/internal/worker/runs/r-1");

        ActivityDecisionBodyAdvice.capture(request, new Rename("comment", "name"));

        assertThat(ActivityRequestDetails.snapshot(request)).isEmpty();
    }

    // ---------- идентификаторы и режимы тела: общее правило фактов тела для контроллера журнала ----------

    /** Правило журнала: контроллер пакета REST со стереотипом контроллера записывается; прочие классы — нет. */
    @Test
    void journalRuleTakesRestControllersOfTheApiPackageOnly() {
        assertThat(UserActivityHttpInterceptor.journals(Decisions.class)).isTrue();
        assertThat(UserActivityHttpInterceptor.journals(Object.class)).isFalse();
        assertThat(UserActivityHttpInterceptor.journals(UnmarkedController.class)).isFalse();
    }

    /** Из тела совет запоминает идентификаторы и режимы; текст запроса и ветку — содержимое — не читает. */
    @Test
    void identifiersAndModesOfTheBodyAreRememberedAndContentIsNot() throws Exception {
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Runs())
                .setControllerAdvice(new ActivityDecisionBodyAdvice())
                .addInterceptors(remembering(seen))
                .build();

        mvc.perform(MockMvcRequestBuilders.post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"project_id\":\"22222222-2222-2222-2222-222222222222\","
                                + "\"flow_canonical_name\":\"feature-to-pr\",\"feature_request\":\"сделай мне фичу\","
                                + "\"ai_session_mode\":\"AUTO\",\"publish_mode\":\"MR\",\"gate_mode\":\"HUMAN\","
                                + "\"work_branch\":\"feature/x\",\"debug_mode\":true,"
                                + "\"hook_ids\":[\"33333333-3333-3333-3333-333333333333\"]}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertThat(seen.get()).containsEntry("project_id", "22222222-2222-2222-2222-222222222222")
                .containsEntry("flow_canonical_name", "feature-to-pr")
                .containsEntry("ai_session_mode", "AUTO").containsEntry("publish_mode", "MR")
                .containsEntry("gate_mode", "HUMAN").containsEntry("debug_mode", true)
                .containsEntry("hook_ids", List.of("33333333-3333-3333-3333-333333333333"));
        assertThat(seen.get()).doesNotContainKeys("feature_request", "work_branch");
    }

    /** Контроллер вне правила журнала: совет не запоминает факты тела его метода; метод своего — запоминает. */
    @Test
    void bodyOfAControllerOutsideTheJournalRuleIsNotRead() throws Exception {
        Object body = Map.of("run_id", "run-1");
        MockHttpServletRequest inside = new MockHttpServletRequest("POST", "/api/runs");
        MockHttpServletRequest outside = new MockHttpServletRequest("POST", "/api/outside");
        ActivityDecisionBodyAdvice advice = new ActivityDecisionBodyAdvice();
        try {
            RequestContextHolder.setRequestAttributes(new ServletWebRequest(inside));
            advice.afterBodyRead(body, null, parameter(Decisions.class, "decide"), Map.class, null);
            RequestContextHolder.setRequestAttributes(new ServletWebRequest(outside));
            advice.afterBodyRead(body, null, parameter(UnmarkedController.class, "save"), Map.class, null);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        assertThat(ActivityRequestFacts.of(inside)).containsKey("run_id");
        assertThat(ActivityRequestFacts.of(outside)).isEmpty();
    }

    /** Параметр тела метода контроллера — по нему совет узнаёт контроллер. */
    private static MethodParameter parameter(Class<?> controller, String method) throws NoSuchMethodException {
        return new MethodParameter(controller.getMethod(method, Map.class), 0);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder post(String path) {
        return MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content("{\"run_id\":\"run-1\"}");
    }

    // ---------- тела и контроллеры теста ----------

    record Decision(String verdict, String comment, String reviewerRole) {
    }

    record Start(String initialVerdict, String comment, Rework rework) {
    }

    record Rework(String instruction) {
    }

    record Approve(String comment) {
    }

    record Cancel(String comment) {
    }

    record Rename(String comment, String name) {
    }

    record Rejection(String reason, String comment) {
    }

    record Drain(String workerId, UUID incarnationId) {
    }

    record Confirm(String workerId, UUID incarnationId, UUID predecessorIncarnationId, String comment) {
    }

    record FlowSave(String name, String lifecycleStatus, String flowKind, String riskLevel, String scope,
                    Boolean publish, Boolean release, String baseVersion, String flowYaml) {
    }

    record SkillSave(String name, List<String> files, String skillMarkdown) {
    }

    enum Screen {
        RUN_CONSOLE
    }

    record Ui(Screen screen, String mode) {
    }

    record EntityId(String type, String id) {
    }

    record ChatBody(String message, Ui ui,
                    @com.fasterxml.jackson.annotation.JsonProperty("entity_ids") List<EntityId> entityIds,
                    List<Map<String, Object>> changes, String model) {
    }

    record Reply(String reply) {
    }

    @RestController
    static class Decisions {

        @PostMapping("/api/runtime/gates/{gateId}/review-decision")
        public Reply decide(@RequestBody Map<String, Object> body) {
            return new Reply("done");
        }
    }

    @RestController
    static class AssistantChat {

        @PostMapping("/api/assistant/conversations/{id}/chat")
        public Reply chat(@PathVariable String id, @RequestBody ChatBody body) {
            return new Reply("done");
        }

        @PostMapping("/api/assistant/conversations/{id}/chat/stream")
        public Reply stream(@PathVariable String id, @RequestBody ChatBody body) {
            return new Reply("done");
        }
    }

    @RestController
    static class Runs {

        @PostMapping("/api/runs")
        public Reply create(@RequestBody CreateRun body) {
            return new Reply("done");
        }
    }

    record CreateRun(
            @com.fasterxml.jackson.annotation.JsonProperty("project_id") UUID projectId,
            @com.fasterxml.jackson.annotation.JsonProperty("flow_canonical_name") String flowCanonicalName,
            @com.fasterxml.jackson.annotation.JsonProperty("feature_request") String featureRequest,
            @com.fasterxml.jackson.annotation.JsonProperty("ai_session_mode") String aiSessionMode,
            @com.fasterxml.jackson.annotation.JsonProperty("publish_mode") String publishMode,
            @com.fasterxml.jackson.annotation.JsonProperty("gate_mode") String gateMode,
            @com.fasterxml.jackson.annotation.JsonProperty("work_branch") String workBranch,
            @com.fasterxml.jackson.annotation.JsonProperty("debug_mode") boolean debugMode,
            @com.fasterxml.jackson.annotation.JsonProperty("hook_ids") List<UUID> hookIds) {
    }

    /** Класс без стереотипа контроллера: правилом журнала не признаётся (проверка правила выше). */
    static class UnmarkedController {

        public void save(@RequestBody Map<String, Object> body) {
        }
    }

    @RestController
    static class Clarifications {

        @PostMapping("/api/gates/{gateId}/answer-clarification")
        public Reply answer(@PathVariable String gateId, @RequestBody JsonNode body) {
            return new Reply("done");
        }
    }

    private void route(String pattern) {
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
    }

    private static HandlerInterceptor snapshotting(AtomicReference<Map<String, Object>> seen) {
        return new HandlerInterceptor() {
            @Override
            public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                seen.set(ActivityRequestDetails.snapshot(req));
            }
        };
    }

    /** Перехватчик после ответа читает запомненные факты тела. */
    private static HandlerInterceptor remembering(AtomicReference<Map<String, Object>> seen) {
        return new HandlerInterceptor() {
            @Override
            public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                seen.set(ActivityRequestFacts.of(req));
            }
        };
    }
}

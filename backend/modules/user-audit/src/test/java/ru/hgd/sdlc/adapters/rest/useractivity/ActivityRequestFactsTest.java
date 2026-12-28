package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Факты тела запроса против клиента, который подсовывает их сам: имена полей — только знаки имён полей,
 * значения под именами идентификаторов — только идентификаторы, известные идентификаторы не вытесняются
 * полями-заполнителями, а посторонние акцессоры объекта журнал не читает.
 */
class ActivityRequestFactsTest {

    private static final String PROJECT = "22222222-2222-2222-2222-222222222222";

    @Test
    void fieldNamesAreLimitedToFieldNameCharacters() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id\n", PROJECT);
        body.put("project_id\u0001", PROJECT);
        body.put("project id", PROJECT);
        body.put("<script>_id", "x");
        body.put("x".repeat(70) + "_id", "y");
        body.put("project_id", PROJECT);

        assertThat(ActivityRequestFacts.read(body)).containsOnlyKeys("project_id").containsEntry("project_id", PROJECT);
    }

    @Test
    void ValuesUnderIdentifierNamesAreIdentifiersOnly() {
        assertThat(ActivityRequestFacts.read(Map.of("id", true))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("id", "<script>alert(1)</script>"))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", "run 1"))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", " run-1"))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", "run\u00001"))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", new BigInteger("1" + "0".repeat(400))))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", 1.5))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", "x".repeat(200)))).isEmpty();
        assertThat(ActivityRequestFacts.read(Map.of("run_id", List.of("run-1", "with space")))).isEmpty();
        // режим — любой скаляр: логическое значение имеет смысл только у него
        assertThat(ActivityRequestFacts.read(Map.of("debug_mode", true))).containsEntry("debug_mode", true);
        assertThat(ActivityRequestFacts.read(Map.of("publish_mode", "mr"))).containsEntry("publish_mode", "mr");
        // целое число в пределах длинного — идентификатор
        assertThat(ActivityRequestFacts.read(Map.of("node_id", 42))).containsEntry("node_id", "42");
        assertThat(ActivityRequestFacts.read(Map.of("hook_ids", List.of(UUID.randomUUID(), 7))))
                .containsKey("hook_ids");
        // каноническое имя с знаком @ и точкой, путь с наклонной чертой — идентификаторы
        assertThat(ActivityRequestFacts.read(Map.of("flow_canonical_name", "feature-to-pr@0.1")))
                .containsEntry("flow_canonical_name", "feature-to-pr@0.1");
    }

    @Test
    void KnownIdentifiersAreNotCrowdedOutByFillerFields() {
        Map<String, Object> body = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            body.put("filler_" + i + "_id", "f-" + i);
        }
        body.put("project_id", PROJECT);
        body.put("run_id", "run-1");

        Map<String, Object> facts = ActivityRequestFacts.read(body);

        assertThat(facts).containsEntry("project_id", PROJECT).containsEntry("run_id", "run-1").hasSize(32);
    }

    @Test
    void RawJsonBodyIsReadTheSameWayAsParsedObjects() throws Exception {
        JsonNode body = new ObjectMapper().readTree("{\"project_id\":\"" + PROJECT + "\",\"debug_mode\":true,"
                + "\"id\":\"<script>alert(1)</script>\",\"hook_ids\":[\"33333333-3333-3333-3333-333333333333\",5]}");

        assertThat(ActivityRequestFacts.read(body)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "project_id", PROJECT, "debug_mode", true,
                "hook_ids", List.of("33333333-3333-3333-3333-333333333333", "5")));
    }

    @Test
    void GettersOfABeanAreReadOnlyForWantedFields() {
        ProbedBody body = new ProbedBody();

        Map<String, Object> facts = ActivityRequestFacts.read(body);

        assertThat(facts).containsEntry("team_id", "team-9");
        assertThat(body.contentReads.get()).isZero();
        assertThat(body.explosiveReads.get()).isZero();
    }

    @Test
    void BodyThatCannotBeReadLeavesNoFacts() {
        assertThat(ActivityRequestFacts.read("text")).isEmpty();
        assertThat(ActivityRequestFacts.read(List.of("a"))).isEmpty();
        assertThat(ActivityRequestFacts.read(new ExplodingBody())).isEmpty();
    }

    /** Поле под именем секрета идентификатором не считается: в событие оно не попадает. */
    @Test
    void factsNamedAsSecretsStayOutOfTheEvent() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ActivityRequestFacts.remember(request, Map.of("project_id", PROJECT, "client_secret_id", "client_secret_value"));

        assertThat(ActivityRequestDetails.bodyFacts(request, new DefaultActivityDetailsSanitizer(new ObjectMapper())))
                .containsOnlyKeys("project_id").containsEntry("project_id", PROJECT);
    }

    static class ProbedBody {
        final AtomicInteger contentReads = new AtomicInteger();
        final AtomicInteger explosiveReads = new AtomicInteger();
        private final String teamId = "team-9";

        public String getTeamId() {
            return teamId;
        }

        public String getDescription() {
            contentReads.incrementAndGet();
            return "текст запроса";
        }

        public String getToken() {
            explosiveReads.incrementAndGet();
            throw new IllegalStateException("must not be called");
        }
    }

    static class ExplodingBody {
        public String getProjectId() {
            throw new IllegalStateException("unreadable body");
        }
    }
}

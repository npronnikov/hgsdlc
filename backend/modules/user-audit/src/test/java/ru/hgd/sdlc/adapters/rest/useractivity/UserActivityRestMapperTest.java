package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Строка страницы в wire-формате: аудитору — событие целиком, читателю факта — ровно поля факта.
 * Вид строки выбирает сервер по праву читателя, поэтому скрытых и служебных ключей в маске нет
 * даже там, где в самой строке они заполнены.
 */
class UserActivityRestMapperTest {

    /** Всё, что отвечает на вопросы «кто», «над чем», «откуда», «что именно изменилось», и служебные столбцы строки. */
    private static final List<String> HIDDEN_FIELDS = List.of(
            "seq", "schema_version", "user_id", "username_snapshot", "entity_type", "entity_id", "entity_title",
            "project_id", "ip", "user_agent", "http_method", "http_path", "on_behalf_of", "request_id", "session_id",
            "auth_method", "source_node", "error_message", "details", "error_code", "is_scheduled", "coalesce_count");

    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final UserActivityRestMapper mapper = new UserActivityRestMapper(json);

    // маскированная страница: каждая строка — ровно поля факта, и в странице сказано, что она без контекста
    @Test
    void maskedPageCarriesOnlyTheFactFieldsAndSaysItIsMasked() throws Exception {
        UserActivityEventEntity fact = UserActivityFacts.of(everyFieldFilled());

        JsonNode page = json.readTree(json.writeValueAsString(
                mapper.toPageResponse(new UserActivityPage(List.of(fact, fact), "cursor", null, null, null, true))));

        assertThat(page.path("masked").asBoolean()).isTrue();
        assertThat(page.path("next_cursor").asText()).isEqualTo("cursor");
        assertThat(page.path("items")).hasSize(2);
        // порядок ключей в JSON-объекте не значим — важен состав
        for (JsonNode item : page.path("items")) {
            assertThat(fields(item)).containsExactlyInAnyOrderElementsOf(UserActivityFacts.FIELDS);
        }
        JsonNode first = page.path("items").get(0);
        assertThat(first.path("occurred_at").asText()).isEqualTo("2026-11-23T10:15:30Z");
        assertThat(first.path("event_type").asText()).isEqualTo("USER_MUTATION");
        assertThat(first.path("category").asText()).isEqualTo("user_mutation");
        assertThat(first.path("action").asText()).isEqualTo("admin.user.created");
        assertThat(first.path("result").asText()).isEqualTo("SUCCESS");
        // HTTP-статус — часть факта записи
        assertThat(first.path("status_code").asInt()).isEqualTo(201);
    }

    // строка приходит в маппер целиком (хранилище не выбирало столбцы): в маске всё равно только поля факта —
    // ни запрещённого ключа с null, ни служебного столбца с нулём
    @Test
    void maskedRowHasNoHiddenKeyEvenWhenTheRowIsWhole() throws Exception {
        UserActivityEventEntity whole = everyFieldFilled();

        JsonNode item = maskedPage(List.of(whole)).path("items").get(0);

        List<String> fields = fields(item);
        assertThat(fields).containsExactlyInAnyOrderElementsOf(UserActivityFacts.FIELDS);
        for (String hidden : HIDDEN_FIELDS) {
            assertThat(fields).as("field %s of a masked row", hidden).doesNotContain(hidden);
        }
        assertThat(item.toString())
                .doesNotContain("alice").doesNotContain("Alice").doesNotContain("10.0.0.1").doesNotContain("req-1")
                .doesNotContain("validation_failed").doesNotContain("\"name\"").doesNotContain("boom");
    }

    // пустой HTTP-статус не выдаётся вовсе — как и прочие отсутствующие поля журнала; остальные поля факта на месте
    @Test
    void absentStatusCodeIsNotGivenOutAndTheOtherFactFieldsStay() throws Exception {
        UserActivityEventEntity event = everyFieldFilled();
        event.setStatusCode(null);

        JsonNode item = maskedPage(List.of(event)).path("items").get(0);

        assertThat(item.has("status_code")).isFalse();
        assertThat(item.hasNonNull("occurred_at")).isTrue();
        assertThat(item.hasNonNull("event_type")).isTrue();
        assertThat(item.hasNonNull("category")).isTrue();
        assertThat(item.hasNonNull("action")).isTrue();
        assertThat(item.hasNonNull("result")).isTrue();
    }

    // аудитору — событие целиком: контекст, данные и служебные столбцы на месте, отметки маскировки нет
    @Test
    void auditorsPageKeepsTheWholeEventAndIsNotMarkedMasked() throws Exception {
        UserActivityEventEntity whole = everyFieldFilled();

        JsonNode page = json.readTree(json.writeValueAsString(mapper.toEventResponse(whole)));

        List<String> fields = fields(page);
        assertThat(fields).contains("seq", "schema_version", "status_code", "error_code", "is_scheduled", "coalesce_count",
                "user_id", "username_snapshot", "entity_type", "entity_id", "entity_title", "project_id", "ip", "user_agent",
                "http_method", "http_path", "on_behalf_of", "request_id", "session_id", "auth_method", "source_node",
                "error_message", "details");
        assertThat(fields).containsAll(UserActivityFacts.FIELDS);
        assertThat(page.path("user_id").asText()).isEqualTo("alice");
        assertThat(page.path("status_code").asInt()).isEqualTo(201);
        assertThat(page.path("seq").asLong()).isEqualTo(30L);
        assertThat(page.path("schema_version").asInt()).isEqualTo(3);

        JsonNode unmasked = json.readTree(json.writeValueAsString(
                mapper.toPageResponse(new UserActivityPage(List.of(whole), null))));
        assertThat(unmasked.has("masked")).isFalse();
        assertThat(fields(unmasked.path("items").get(0))).isEqualTo(fields);
    }

    private JsonNode maskedPage(List<UserActivityEventEntity> items) throws Exception {
        return json.readTree(json.writeValueAsString(
                mapper.toPageResponse(new UserActivityPage(items, null, 7L, 0, 2, true))));
    }

    private static List<String> fields(JsonNode node) {
        List<String> fields = new ArrayList<>();
        for (Iterator<String> names = node.fieldNames(); names.hasNext();) {
            fields.add(names.next());
        }
        return fields;
    }

    /** Событие, у которого заполнено каждое поле строки журнала: в маске не должно остаться ничего вне факта. */
    private static UserActivityEventEntity everyFieldFilled() {
        return UserActivityEventEntity.builder()
                .id(UUID.fromString("0193b1c8-7b6e-7c3d-9a5e-2f4b6d8e0a1c")).seq(30)
                .occurredAt(Instant.parse("2026-11-23T10:15:30Z")).schemaVersion(3)
                .userId("alice").usernameSnapshot("Alice")
                .eventType(UserActivityType.USER_MUTATION).action("admin.user.created")
                .entityType("user").entityId("42").entityTitleSnapshot("Alice")
                .projectId(UUID.fromString("22222222-2222-2222-2222-222222222222"))
                .result(ActivityResult.SUCCESS).errorCode("validation_failed").errorMessage("boom")
                .ip("10.0.0.1").userAgent("JUnit/1").httpMethod("POST").httpPath("/api/admin/users")
                .requestId("req-1").statusCode(201).onBehalfOf("bob")
                .scheduled(true).coalesceCount(3).detailsJson("{\"name\":\"alice\"}")
                .sessionId("s-1").authMethod("session").sourceNode("node-1")
                .build();
    }
}

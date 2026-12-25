package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Состав факта записи: один список столбцов — и для запроса к хранилищу, и для того, что уходит наружу. */
class UserActivityFactsTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    /** Всё, что отвечает на вопросы «кто», «над чем», «откуда» и «что именно изменилось», и служебные столбцы строки. */
    private static final List<String> HIDDEN_COLUMNS = List.of(
            "id", "schema_version", "user_id", "username_snapshot", "entity_type", "entity_id", "entity_title_snapshot",
            "project_id", "ip", "user_agent", "http_method", "http_path", "request_id", "on_behalf_of", "session_id",
            "auth_method", "source_node", "error_message", "details_json",
            "error_code", "is_scheduled", "coalesce_count");

    // маска — время, класс действия, результат и HTTP-статус; номер строки читается ради курсора и наружу не идёт
    @Test
    void columnsAreTimeClassOfActionResultAndStatusPlusTheRowNumberForNavigation() {
        assertThat(UserActivityFacts.COLUMNS).containsExactly(
                "seq", "occurred_at", "event_type", "action", "result", "status_code");
        assertThat(UserActivityFacts.FIELDS).containsExactly(
                "occurred_at", "event_type", "category", "action", "result", "status_code");
    }

    // в столбцах маски нет ни контекста, ни данных, ни служебных столбцов — и в полях, что уходят наружу, тоже
    @Test
    void neitherColumnsNorFieldsNameContextDataOrServiceColumns() {
        assertThat(UserActivityFacts.COLUMNS).doesNotContainAnyElementsOf(HIDDEN_COLUMNS);
        assertThat(UserActivityFacts.FIELDS).doesNotContainAnyElementsOf(HIDDEN_COLUMNS)
                .doesNotContain("seq");
    }

    // поля наружу выводятся из столбцов: каждое поле — столбец списка либо категория, выведенная из типа события
    @Test
    void everyFieldIsAReadColumnOrTheCategoryDerivedFromTheEventType() {
        assertThat(UserActivityFacts.FIELDS).doesNotContain("id", "entity_title");
        assertThat(UserActivityFacts.FIELDS.stream().filter(field -> !"category".equals(field)).toList())
                .containsExactlyElementsOf(UserActivityFacts.COLUMNS.stream().filter(column -> !"seq".equals(column)).toList());
        assertThat(UserActivityFacts.FIELDS.indexOf("category")).isEqualTo(UserActivityFacts.FIELDS.indexOf("event_type") + 1);
    }

    // копия заполняется только по списку столбцов: у события, где заполнено каждое поле, в факте нет ничего вне списка
    @Test
    void copyKeepsOnlyTheFactColumns() {
        UserActivityEventEntity whole = everyFieldFilled();

        UserActivityEventEntity fact = UserActivityFacts.of(whole);

        // столбцы списка перенесены — каждый со значением
        assertThat(fact.getSeq()).isEqualTo(30L);
        assertThat(fact.getOccurredAt()).isEqualTo(NOW);
        assertThat(fact.getEventType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(fact.getAction()).isEqualTo("admin.user.created");
        assertThat(fact.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(fact.getStatusCode()).isEqualTo(201);
        // столбец факта без значения остаётся пустым, а не нулём
        whole.setStatusCode(null);
        assertThat(UserActivityFacts.of(whole).getStatusCode()).isNull();
        // ни одного значения вне списка: свойства строки, не входящие в факт, пустые
        assertThat(nonEmptyPropertiesOutside(fact, Set.of("seq", "occurredAt", "eventType", "action", "result", "statusCode")))
                .isEmpty();
    }

    // копия не меняет исходное событие: аудитору оно нужно целиком
    @Test
    void copyLeavesTheEventIntact() {
        UserActivityEventEntity whole = everyFieldFilled();

        UserActivityFacts.of(whole);

        assertThat(whole.getUserId()).isEqualTo("alice");
        assertThat(whole.getIp()).isEqualTo("10.0.0.1");
        assertThat(whole.getDetailsJson()).isEqualTo("{\"name\":\"alice\"}");
        assertThat(whole.isScheduled()).isTrue();
        assertThat(whole.getCoalesceCount()).isEqualTo(3);
        assertThat(whole.getSchemaVersion()).isEqualTo(3);
        assertThat(whole.getErrorCode()).isEqualTo("validation_failed");
    }

    /** Свойства события, у которых есть значение, кроме разрешённых: свойства — как у Lombok-геттеров строки. */
    private static List<String> nonEmptyPropertiesOutside(UserActivityEventEntity event, Set<String> allowed) {
        List<String> filled = new ArrayList<>();
        for (Method getter : UserActivityEventEntity.class.getMethods()) {
            if (getter.getParameterCount() != 0 || Modifier.isStatic(getter.getModifiers()) || "getClass".equals(getter.getName())) {
                continue;
            }
            String property = propertyOf(getter.getName());
            if (property == null || allowed.contains(property)) {
                continue;
            }
            Object value;
            try {
                value = getter.invoke(event);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
            boolean empty = value == null || value.equals(false) || value.equals(0) || value.equals(0L);
            if (!empty) {
                filled.add(property);
            }
        }
        return filled;
    }

    private static String propertyOf(String getter) {
        if (getter.startsWith("get") && getter.length() > 3) {
            return Character.toLowerCase(getter.charAt(3)) + getter.substring(4);
        }
        if (getter.startsWith("is") && getter.length() > 2) {
            return Character.toLowerCase(getter.charAt(2)) + getter.substring(3);
        }
        return null;
    }

    /** Событие, у которого заполнено каждое поле строки журнала. */
    static UserActivityEventEntity everyFieldFilled() {
        return UserActivityEventEntity.builder()
                .id(UUID.fromString("0193b1c8-7b6e-7c3d-9a5e-2f4b6d8e0a1c")).seq(30).occurredAt(NOW).schemaVersion(3)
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

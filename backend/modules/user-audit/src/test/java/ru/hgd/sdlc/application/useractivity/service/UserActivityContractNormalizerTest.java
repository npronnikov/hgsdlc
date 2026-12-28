package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Проверка события контракта читателем топика: событие, подготовленное записью по HTTP, годно для таблицы
 * как есть; длиннее колонки, с незамаскированным секретом или с текстом ошибки — отвергается с именем поля.
 */
class UserActivityContractNormalizerTest {

    private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
    private static final String ID = "8f4d2a6e-0b1c-4d5e-9f60-718293a4b5c6";
    /** Событие контракта, у которого каждое поле готово для таблицы. */
    private static final String EVENT = """
            {"id":"%s","occurred_at":"2026-12-07T10:15:30Z","user_id":"alice",
             "username_snapshot":"Alice","event_type":"USER_MUTATION","action":"project.marker","entity_type":"project",
             "entity_id":"p-1","result":"SUCCESS","ip":"203.0.113.42","http_method":"POST",
             "http_path":"/api/projects/p-1","request_id":"req-1","status_code":200,"coalesce_count":1}
            """.formatted(ID);

    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new ObjectMapper());

    // событие, которое готовит запись по HTTP, читатель пропускает как есть: маски, усечение по колонкам,
    // исполнитель запроса по API-ключу с замаскированным именем и сведения с замаскированными секретами
    @Test
    void eventPreparedByTheCaptureIsAcceptedAsItIs() {
        UserActivityEvent prepared = UserActivityEventMapper.toContract(UserActivityEventFactory.create(
                UserActivityRecord.builder().id(java.util.UUID.fromString(ID)).type(UserActivityType.USER_MUTATION)
                        .action("project.update").userId("u".repeat(300)).displayName("Alice")
                        .entityType("project").entityId("p-1").entityTitle("Token abcdefgh12345678")
                        .onBehalfOf("api_key:ci-" + "k".repeat(40))
                        .details(Map.of("password", "hunter2-secret-value", "attempt", 3))
                        .build(),
                new ActivityRequestContext("203.0.113.42", "curl/8", "PATCH",
                        "/api/projects/p-1?token=abcdefgh12345678", "req-1", 204),
                sanitizer, AT, "node-1"));
        assertThat(prepared.userId()).hasSize(128);
        assertThat(prepared.details()).containsEntry("password", "[redacted]");

        assertThat(UserActivityContractNormalizer.requireStorable(prepared, sanitizer)).isSameAs(prepared);
    }

    @Test
    void eventOfTheContractWithoutOptionalFieldsIsAcceptedAsItIs() {
        UserActivityEvent event = UserActivityEventJson.read(EVENT);

        assertThat(UserActivityContractNormalizer.requireStorable(event, sanitizer)).isSameAs(event);
    }

    // сведения, которые запись уже маскировала и усекла: маска под именем секрета, счётчик под счётным именем
    // и признак усечения остаются как есть — проверка не режет готовое событие второй раз
    @Test
    void detailsAlreadyMaskedAndReducedByTheCaptureAreAcceptedAsTheyAre() {
        String json = EVENT.replace("\"status_code\":200", "\"status_code\":200,\"details\":{"
                + "\"password\":\"[redacted]\",\"assistant_staleness_margin_tokens\":5,"
                + "\"auth\":{\"type\":\"gitlab\",\"token\":\"[redacted]\"},\"role_source\":\"token\","
                + "\"_truncated\":true,\"_dropped_keys\":0}");
        UserActivityEvent event = UserActivityEventJson.read(json);

        assertThat(UserActivityContractNormalizer.requireStorable(event, sanitizer)).isSameAs(event);
    }

    // длиннее колонки, с секретом в клиентском тексте или в сведениях, с текстом ошибки: не годно, и названо поле
    @ParameterizedTest(name = "{0}")
    @MethodSource("notPrepared")
    void eventNotPreparedByTheCaptureIsRejectedWithTheField(String field, String json) {
        assertThatThrownBy(() -> UserActivityContractNormalizer.requireStorable(UserActivityEventJson.read(json), sanitizer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("user_activity_event_not_normalized: " + field);
    }

    static Stream<Arguments> notPrepared() {
        return Stream.of(
                replaced("user_id", "\"user_id\":\"alice\"", "\"user_id\":\"" + "u".repeat(129) + "\""),
                replaced("http_path", "\"http_path\":\"/api/projects/p-1\"", "\"http_path\":\"" + "/p".repeat(300) + "\""),
                replaced("auth_method", "\"ip\":", "\"auth_method\":\"" + "s".repeat(17) + "\",\"ip\":"),
                // секрет в клиентском тексте: значение по имени, схема учётных данных
                replaced("http_path", "\"http_path\":\"/api/projects/p-1\"",
                        "\"http_path\":\"/api/projects/p-1?token=abcdefgh12345678\""),
                replaced("entity_title", "\"entity_id\":\"p-1\"", "\"entity_id\":\"p-1\",\"entity_title\":\"Token abcdefgh12345678\""),
                replaced("user_agent", "\"ip\":", "\"user_agent\":\"curl password=hunter2-secret-value\",\"ip\":"),
                replaced("on_behalf_of", "\"ip\":", "\"on_behalf_of\":\"bob password=hunter2-secret-value\",\"ip\":"),
                // сведения: секрет по имени ключа и строка длиннее предела сведений
                replaced("details", "\"status_code\":200", "\"status_code\":200,\"details\":{\"password\":\"hunter2-secret-value\"}"),
                replaced("details", "\"status_code\":200", "\"status_code\":200,\"details\":{\"note\":\"" + "n".repeat(600) + "\"}"),
                // секрет спрятан во вложении и в списке, а не лежит под именем на верхнем уровне
                replaced("details", "\"status_code\":200",
                        "\"status_code\":200,\"details\":{\"nested\":{\"token\":\"abcdefgh12345678\"}}"),
                replaced("details", "\"status_code\":200",
                        "\"status_code\":200,\"details\":{\"changes\":[\"old password=hunter2-secret-value\"]}"),
                // сведения целиком длиннее предела события
                replaced("details", "\"status_code\":200",
                        "\"status_code\":200,\"details\":{\"note\":\"" + "n".repeat(AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH + 1) + "\"}"),
                // текст ошибки журнал не хранит
                replaced("error_message", "\"ip\":", "\"error_message\":\"boom\",\"ip\":"));
    }

    private static Arguments replaced(String field, String was, String now) {
        assertThat(EVENT).contains(was);
        return Arguments.of(field, EVENT.replace(was, now));
    }
}

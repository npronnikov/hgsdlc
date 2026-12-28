package ru.hgd.sdlc.application.useractivity.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserActivityEventJsonTest {

    private static final UUID ID = UUID.fromString("0193b1c8-7b6e-7c3d-9a5e-2f4b6d8e0a1c");

    @Test
    void roundTripKeepsEveryField() throws Exception {
        UserActivityEvent event = fullEvent();

        String json = UserActivityEventJson.write(event);
        UserActivityEvent read = UserActivityEventJson.read(json);

        assertThat(read).isEqualTo(event);
        JsonNode node = new ObjectMapper().readTree(json);
        assertThat(node.get("schema_version").asInt()).isEqualTo(1);
        assertThat(node.get("occurred_at").asText()).isEqualTo("2026-12-07T10:15:30.123Z");
        assertThat(node.get("event_type").asText()).isEqualTo("LOGIN");
        assertThat(node.get("entity_title").asText()).isEqualTo("Сессия входа");
        assertThat(node.get("coalesce_count").asInt()).isEqualTo(3);
        assertThat(node.get("error_code").asText()).isEqualTo("invalid_credentials");
        assertThat(node.get("status_code").asInt()).isEqualTo(200);
    }

    @Test
    void absentOptionalFieldsAreNotWrittenAtAll() {
        String json = UserActivityEventJson.write(minimalEvent());

        assertThat(json)
                .doesNotContain("error_code").doesNotContain("details").doesNotContain("entity_")
                .doesNotContain("ip").doesNotContain("on_behalf_of").doesNotContain("project_id");
        assertThat(json).contains("\"scheduled\":false").contains("\"coalesce_count\":1");
    }

    @Test
    void unknownFieldOfANewerSchemaDoesNotBreakTheReader() {
        String json = UserActivityEventJson.write(minimalEvent()).replaceFirst("\\{", "{\"future_field\":\"x\",");

        assertThat(UserActivityEventJson.read(json)).isEqualTo(minimalEvent());
    }

    @Test
    void absentSchemaVersionMeansTheFirstVersion() {
        String json = UserActivityEventJson.write(minimalEvent())
                .replaceFirst("\"schema_version\":1,", "");

        assertThat(UserActivityEventJson.read(json).schemaVersion()).isEqualTo(UserActivityEvent.SCHEMA_VERSION);
    }

    @Test
    void missingRequiredFieldIsRejected() {
        String json = UserActivityEventJson.write(minimalEvent())
                .replaceFirst("\"user_id\":\"alice\",", "");

        assertThatThrownBy(() -> UserActivityEventJson.read(json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("user_id");
    }

    @Test
    void unknownEnumValueIsRejectedSoTheRowStaysReadable() {
        String json = UserActivityEventJson.write(minimalEvent())
                .replaceFirst("\"event_type\":\"LOGIN\"", "\"event_type\":\"SOMETHING_NEW\"");

        assertThatThrownBy(() -> UserActivityEventJson.read(json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("event_type");
    }

    @Test
    void malformedJsonIsRejected() {
        assertThatThrownBy(() -> UserActivityEventJson.read("not json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("malformed");
        assertThatThrownBy(() -> UserActivityEventJson.read(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void detailsRoundTripAndAbsentDetailsStayNull() {
        Map<String, Object> details = Map.of("attempt", 2, "tags", List.of("a", "b"));

        assertThat(UserActivityEventJson.readDetails(UserActivityEventJson.writeDetails(details))).isEqualTo(details);
        assertThat(UserActivityEventJson.writeDetails(null)).isNull();
        assertThat(UserActivityEventJson.writeDetails(Map.of())).isNull();
        assertThat(UserActivityEventJson.readDetails(null)).isNull();
        assertThat(UserActivityEventJson.readDetails("  ")).isNull();
        assertThat(UserActivityEventJson.readDetails("null")).isNull();
        assertThat(UserActivityEventJson.readDetails("{}")).isNull();
    }

    @Test
    void unparsableStoredDetailsAreKeptAsAMarkerInsteadOfBeingLost() {
        Map<String, Object> details = UserActivityEventJson.readDetails("{not json");

        assertThat(details).containsKey("_unparseable");
        assertThat(details.get("_unparseable")).isEqualTo("{not json");
    }

    @Test
    void emptyDetailsAndCoalesceBelowOneAreNormalised() {
        UserActivityEvent event = new UserActivityEvent(null, ID, Instant.EPOCH, "alice", null, "LOGIN", "auth.login",
                null, null, null, null, "SUCCESS", null, null, null, null, null, null, null, null, false, 0, Map.of(), null, null, null, null);

        assertThat(event.schemaVersion()).isEqualTo(1);
        assertThat(event.coalesceCount()).isEqualTo(1);
        assertThat(event.details()).isNull();
    }

    private static UserActivityEvent minimalEvent() {
        return new UserActivityEvent(null, ID, Instant.parse("2026-12-07T10:15:30Z"), "alice", null, "LOGIN",
                "auth.login", null, null, null, null, "SUCCESS", null, null, null, null, null, null, null, null,
                false, 1, null, null, null, null, null);
    }

    private static UserActivityEvent fullEvent() {
        return new UserActivityEvent(null, ID, Instant.parse("2026-12-07T10:15:30.123Z"), "alice", "Alice A.",
                "LOGIN", "auth.login", "auth_session", "s-1", "Сессия входа",
                UUID.fromString("11111111-1111-1111-1111-111111111111"), "SUCCESS", "invalid_credentials",
                "203.0.113.42", "UA/1", "POST", "/api/auth/login", "req-1", 200, "api_key:ci", false, 3,
                Map.of("session", "s-1", "attempt", 2), null, null, null, null);
    }
}

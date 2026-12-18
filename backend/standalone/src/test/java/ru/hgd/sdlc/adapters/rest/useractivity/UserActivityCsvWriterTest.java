package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityCsvWriterTest {

    @Test
    void rowCarriesTheRequestIdOfTheEvent() {
        String csv = csv(event("req-1", "JUnit/1"));

        assertThat(lines(csv).get(0)).contains(";request_id;session_id;");
        assertThat(lines(csv).get(1)).contains(";req-1;");
    }

    @Test
    void rowCarriesTheSchemaVersionInALastColumnAfterTheFormerOnes() {
        List<String> lines = lines(csv(event("req-1", "JUnit/1")));

        assertThat(lines.get(0)).startsWith("occurred_at;seq;user_id;").endsWith(";request_id;session_id;auth_method;"
                + "source_node;error_message;schema_version");
        // у остальных колонок позиция та же, что до появления версии схемы
        assertThat(lines.get(1).split(";")).hasSize(lines.get(0).split(";").length).endsWith("1");
        String formerHeader = lines.get(0).substring(0, lines.get(0).length() - ";schema_version".length());
        assertThat(formerHeader.split(";"))
                .containsSequence("request_id", "session_id", "auth_method", "source_node", "error_message");
    }

    @Test
    void cellThatStartsLikeASpreadsheetFormulaIsNeutralised() {
        for (String formula : List.of("=1+1", "+1+1", "-1+1", "@SUM(1)", "\t=1", "\r=1", "\n=1")) {
            String csv = csv(event("req-1", formula));

            // апостроф стоит сразу после разделителя или открывающей кавычки ячейки
            assertThat(csv).as(formula).matches("(?s).*[;\"]'" + java.util.regex.Pattern.quote(formula) + ".*");
        }
    }

    @Test
    void ordinaryCellIsNotChanged() {
        String csv = csv(event("req-1", "Mozilla/5.0 (X11; Linux)"));

        assertThat(lines(csv).get(1)).contains("\"Mozilla/5.0 (X11; Linux)\"");
    }

    private static List<String> lines(String csv) {
        return List.of(csv.substring(1).split("\r\n"));
    }

    private static String csv(UserActivityEventEntity event) {
        return new String(UserActivityCsvWriter.write(List.of(event)), StandardCharsets.UTF_8);
    }

    private static UserActivityEventEntity event(String requestId, String userAgent) {
        return UserActivityEventEntity.builder()
                .id(UUID.randomUUID())
                .seq(7)
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("alice")
                .usernameSnapshot("Alice")
                .eventType(UserActivityType.USER_VIEW)
                .action("projects.get")
                .entityType("project")
                .entityId("p-1")
                .result(ActivityResult.SUCCESS)
                .userAgent(userAgent)
                .requestId(requestId)
                .coalesceCount(1)
                .build();
    }
}

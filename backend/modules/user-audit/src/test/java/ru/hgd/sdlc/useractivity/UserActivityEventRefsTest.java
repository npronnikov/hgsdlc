package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityEventRefs;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityEventRefs.Ref;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Вывод ссылок события на сущности — правило обратного индекса: что считается идентификатором,
 * откуда берётся тип, что пропускается и почему вывод одинаков при каждом вызове.
 */
class UserActivityEventRefsTest {

    private static final Instant T0 = Instant.parse("2026-12-07T10:15:30Z");
    private static final UUID PROJECT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID GATE = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void primaryObjectProjectAndSessionComeFirst() {
        assertThat(UserActivityEventRefs.of(event("run", "r-1", PROJECT, "s-1", null))).containsExactly(
                new Ref("run", "r-1"), new Ref("project", PROJECT.toString()), new Ref("auth_session", "s-1"));
    }

    /** Тип ссылки длиннее своей колонки не индексируется: батч с такой ссылкой отвергла бы вся таблица. */
    @Test
    void referenceTypeLongerThanItsColumnIsNotIndexed() {
        String longKey = "a".repeat(100) + "_id";

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, Map.of(longKey, "x-1"))))
                .containsExactly(new Ref("run", "r-1"));
    }

    @Test
    void missingObjectProjectOrSessionLeavesNoReference() {
        assertThat(UserActivityEventRefs.of(event(null, "r-1", null, null, null))).isEmpty();
        assertThat(UserActivityEventRefs.of(event("  ", "r-1", null, null, null))).isEmpty();
        assertThat(UserActivityEventRefs.of(event("run", " ", PROJECT, null, null)))
                .containsExactly(new Ref("project", PROJECT.toString()));
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, " ", null))).containsExactly(new Ref("run", "r-1"));
        assertThat(UserActivityEventRefs.of(null)).isEmpty();
    }

    @Test
    void identifiersNamedInDetailsAreIndexedUnderTheKeyNameWithoutSuffix() {
        UUID team = UUID.randomUUID();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("schedule_id", "sch-7");
        details.put("conversation_id", "c-1");
        details.put("team_id", team);
        details.put("node_uuid", "n-1");
        details.put("gate_id", 42L);
        details.put("flow_canonical_name", "flow-a@1.0");
        details.put("coding_agent", "qwen");

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details))).containsExactly(
                new Ref("run", "r-1"),
                new Ref("conversation", "c-1"), new Ref("flow", "flow-a@1.0"), new Ref("gate", "42"),
                new Ref("node", "n-1"), new Ref("schedule", "sch-7"), new Ref("team", team.toString()));
    }

    @Test
    void everyElementOfAnIdsListIsIndexed() {
        Map<String, Object> details = Map.of("reviewed_artifact_version_ids", List.of("v-1", "v-2", GATE.toString()),
                "excluded_execution_ids", List.of(), "repositories", List.of("main", "dev"));

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details))).containsExactly(
                new Ref("run", "r-1"), new Ref("reviewed_artifact_version", "v-1"),
                new Ref("reviewed_artifact_version", "v-2"), new Ref("reviewed_artifact_version", GATE.toString()));
    }

    @Test
    void idInsideTheCreatedOrDeletedStateNamesTheEventsOwnEntity() {
        Map<String, Object> details = Map.of(
                "created", Map.of("id", "x-1", "name", "X", "team_id", "t-1"),
                "before", Map.of("id", "x-2", "team_id", "t-2"));

        // ключи обходятся по именам: состояние перед удалением — раньше состояния после создания
        assertThat(UserActivityEventRefs.of(event("project", "x-9", null, null, details))).containsExactly(
                new Ref("project", "x-9"), new Ref("project", "x-2"), new Ref("team", "t-2"),
                new Ref("project", "x-1"), new Ref("team", "t-1"));
    }

    @Test
    void idOfAnEventWithoutAnEntityTypeIsIndexedAsObject() {
        assertThat(UserActivityEventRefs.of(event(null, null, null, null, Map.of("id", "o-1"))))
                .containsExactly(new Ref("object", "o-1"));
    }

    @Test
    void wasAndBecameUnderAnIdentifierNamesBothValues() {
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("new", "t-2");
        diff.put("old", "t-1");

        // значения пары — по именам ключей: new раньше old
        assertThat(UserActivityEventRefs.of(event("user", "u-1", null, null, Map.of("changes", Map.of("team_id", diff)))))
                .containsExactly(new Ref("user", "u-1"), new Ref("team", "t-2"), new Ref("team", "t-1"));
        // было пусто: названа только новая
        Map<String, Object> assigned = new LinkedHashMap<>();
        assigned.put("old", null);
        assigned.put("new", "t-3");
        assertThat(UserActivityEventRefs.of(event("team", "t-3", null, null, Map.of("team_id", assigned))))
                .containsExactly(new Ref("team", "t-3"));
    }

    @Test
    void canonicalNamesAreIndexedUnderTheirKey() {
        Map<String, Object> details = Map.of("flow_canonical_name", "flow-a@1.0", "skill_canonical_name", "skill@2.0",
                "canonical_name", "not-an-identifier-key", "name", "Free name");

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details))).containsExactly(
                new Ref("run", "r-1"), new Ref("flow", "flow-a@1.0"), new Ref("skill", "skill@2.0"));
    }

    @Test
    void maskedValuesAreNotIdentifiers() {
        Map<String, Object> details = Map.of("run_id", "[redacted]", "user_id", "[truncated]", "team_id", "[password typed as username]");

        assertThat(UserActivityEventRefs.of(event(null, "[redacted]", null, "[truncated]", details))).isEmpty();
    }

    @Test
    void shownRecordsOfListViewsAreNotIndexed() {
        Map<String, Object> details = Map.of("view_kind", "resource", "section", "runs", "records_number", 250,
                "shown_ids", List.of("r-1", "r-2", "r-3"),
                "shown_lists", Map.of("workers", List.of(Map.of("id", "w-1")), "teams", List.of(Map.of("id", "t-1"))),
                "shown_ids_truncated", true,
                "query", Map.of("project_id", "p-9", "run_id", "r-9", "flow_canonical_name", "flow@1.0"),
                "filters", Map.of("shown_ids", List.of("r-4"), "run_id", "r-5"));

        assertThat(UserActivityEventRefs.of(event("run_list", "runs", PROJECT, null, details)))
                .containsExactly(new Ref("run_list", "runs"), new Ref("project", PROJECT.toString()), new Ref("run", "r-5"));
    }

    @Test
    void referencesAreCappedAndTheCapIsStable() {
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            details.put("k" + String.format("%03d", i) + "_id", "v" + i);
        }
        List<Ref> refs = UserActivityEventRefs.of(event("run", "r-1", PROJECT, "s-1", details));

        // объект, проект и сессия входят всегда: предел срезает хвост, а не начало
        assertThat(refs).hasSize(AuditJournalDefaults.Refs.MAX_REFS).startsWith(
                new Ref("run", "r-1"), new Ref("project", PROJECT.toString()), new Ref("auth_session", "s-1"));
        assertThat(refs.get(refs.size() - 1)).isEqualTo(new Ref("k060", "v60"));
        assertThat(refs).doesNotHaveDuplicates();
        assertThat(UserActivityEventRefs.of(event("run", "r-1", PROJECT, "s-1", details))).isEqualTo(refs);
    }

    @Test
    void repeatedReferencesDoNotSpendTheCap() {
        // сто контейнеров называют тот же запуск, что и объект события: ссылка одна, предел тратится на прочие
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            details.put("c" + String.format("%03d", i), Map.of("run_id", "r-1"));
        }
        details.put("zz_id", "last");

        assertThat(UserActivityEventRefs.of(event("run", "r-1", PROJECT, null, details))).containsExactly(
                new Ref("run", "r-1"), new Ref("project", PROJECT.toString()), new Ref("zz", "last"));
    }

    @Test
    void duplicatesCollapseAndTheOrderDoesNotDependOnTheMap() {
        Map<String, Object> forward = new LinkedHashMap<>();
        forward.put("run_id", "r-1");
        forward.put("schedule_id", "sch-1");
        forward.put("gate_id", GATE.toString());
        List<Map.Entry<String, Object>> entries = new ArrayList<>(forward.entrySet());
        Collections.reverse(entries);
        Map<String, Object> backward = new LinkedHashMap<>();
        entries.forEach(entry -> backward.put(entry.getKey(), entry.getValue()));
        Map<String, Object> hashed = new HashMap<>(forward);

        List<Ref> expected = List.of(new Ref("run", "r-1"), new Ref("gate", GATE.toString()), new Ref("schedule", "sch-1"));
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, forward))).containsExactlyElementsOf(expected);
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, backward))).containsExactlyElementsOf(expected);
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, hashed))).containsExactlyElementsOf(expected);
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, Map.of("run_id", "r-1"))))
                .containsExactly(new Ref("run", "r-1"));
    }

    @Test
    void valuesThatAreNotIdentifiersAreSkipped() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("a_id", "x".repeat(129));
        details.put("b_id", "with space");
        details.put("c_id", "line\nbreak");
        details.put("d_id", "\t");
        details.put("e_id", "");
        details.put("f_id", Boolean.TRUE);
        details.put("h_id", new StringBuilder("not-a-string"));
        details.put("i_id", List.of(1, Boolean.FALSE, "ok", "[redacted]"));

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details)))
                .containsExactly(new Ref("run", "r-1"), new Ref("i", "1"), new Ref("i", "ok"));
    }

    @Test
    void detailsAreWalkedToTheFourthLevelOnly() {
        Map<String, Object> details = Map.of(
                "a", Map.of("b_id", "b"),
                "x", Map.of("y", Map.of("z_id", "z")),
                "p", Map.of("q", Map.of("s", Map.of("t_id", "t"))),
                "deep", Map.of("l2", Map.of("l3", Map.of("l4", Map.of("l5_id", "too-deep")))),
                "list", List.of(Map.of("outer", Map.of("inner_id", "in-list"))));

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details))).containsExactly(
                new Ref("run", "r-1"), new Ref("b", "b"), new Ref("inner", "in-list"), new Ref("t", "t"), new Ref("z", "z"));
    }

    @Test
    void entityTypeComesFromTheLastDottedSegmentOfTheKey() {
        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null,
                Map.of("repository.branch_id", "br-1", "config.headers.X-Api-Key", "secret-value"))))
                .containsExactly(new Ref("run", "r-1"), new Ref("branch", "br-1"));
    }

    @Test
    void keysThatMerelyEndWithIdLettersAreNotIdentifiers() {
        Map<String, Object> details = Map.of("paid", "x", "ids", "y", "uuid", "z", "valid", true, "id", " ", "_id", "no-type");

        assertThat(UserActivityEventRefs.of(event("run", "r-1", null, null, details))).containsExactly(new Ref("run", "r-1"));
    }

    @Test
    void objectSessionAndTypeAreIndexedAsTheRowStoresThem() {
        UserActivityEvent event = event("t".repeat(70), "i".repeat(130), PROJECT, "s".repeat(70), Map.of("run_id", "i".repeat(130)));

        assertThat(UserActivityEventRefs.of(event)).containsExactly(
                new Ref("t".repeat(64), "i".repeat(128)), new Ref("project", PROJECT.toString()), new Ref("auth_session", "s".repeat(64)));
    }

    @Test
    void signsTheDatabaseDoesNotStoreDoNotReachTheIndex() {
        Map<String, Object> details = Map.of("run_id", "a\u0000b", "node_id", "n\uD8001");

        assertThat(UserActivityEventRefs.of(event("run", "r\u0000-1", null, null, details))).containsExactly(
                new Ref("run", "r-1"), new Ref("node", "n\uFFFD1"), new Ref("run", "ab"));
    }

    @Test
    void isIdentifierRequiresASingleWordWithinTheColumn() {
        assertThat(UserActivityEventRefs.isIdentifier("r-1")).isTrue();
        assertThat(UserActivityEventRefs.isIdentifier("a-b_c.d:e/f@1.0")).isTrue();
        assertThat(UserActivityEventRefs.isIdentifier(GATE.toString())).isTrue();
        assertThat(UserActivityEventRefs.isIdentifier("Billing-service")).isTrue();
        assertThat(UserActivityEventRefs.isIdentifier("я".repeat(128))).isTrue();

        assertThat(UserActivityEventRefs.isIdentifier(null)).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("   ")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("a".repeat(129))).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("[redacted]")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("Billing service")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("H•••• (7)")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("a\tb")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier("a\nb")).isFalse();
        assertThat(UserActivityEventRefs.isIdentifier(" a")).isFalse();
    }

    private static UserActivityEvent event(String entityType, String entityId, UUID projectId, String sessionId,
                                           Map<String, Object> details) {
        return new UserActivityEvent(null, UUID.randomUUID(), T0, "alice", "Alice", "USER_MUTATION", "a.action",
                entityType, entityId, "Title", projectId, "SUCCESS", null, "203.0.113.1", null, "POST", "/api/x", "req-1",
                200, null, false, 1, details, sessionId, "session", "node-1", null);
    }
}

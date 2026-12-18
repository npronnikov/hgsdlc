package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActivityEntityChangesTest {

    private static final UUID PROJECT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String PATTERN = "/api/projects/{projectId}";
    private static final String BEFORE = ActivityEntityChanges.class.getName() + ".before";

    private final ActivityEntityProjection projections = mock(ActivityEntityProjection.class);
    private final ActivityEntityChanges changes = new ActivityEntityChanges(projections);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void diffReportsOnlyChangedFieldsAndOpensNestedObjects() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("name", "Payments");
        before.put("enabled", true);
        before.put("config.args", List.of("a"));
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("url", "http://old");
        config.put("timeout", 30);
        before.put("config", config);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", "Payments 2");
        after.put("enabled", true);
        after.put("config.args", List.of("a"));
        Map<String, Object> newConfig = new LinkedHashMap<>();
        newConfig.put("url", "http://new");
        newConfig.put("timeout", 30);
        newConfig.put("command", "npx");
        after.put("config", newConfig);

        assertThat(ActivityEntityChanges.diff(before, after)).isEqualTo(state(
                "name", state("old", "Payments", "new", "Payments 2"),
                "config.url", state("old", "http://old", "new", "http://new"),
                "config.command", state("old", null, "new", "npx")));
    }

    @Test
    void updateCarriesTheDifferenceOfStates() {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT))).thenReturn(
                Optional.of(state("status", "ACTIVE")), Optional.of(state("status", "ARCHIVED")));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, PATTERN);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("projectId", PROJECT.toString()));

        changes.captureBefore(request, PATTERN);

        assertThat(changes.details(request, "POST", "project", PROJECT.toString(), PROJECT, true))
                .isEqualTo(Map.of("changes", Map.of("status", Map.of("old", "ACTIVE", "new", "ARCHIVED"))));
    }

    @Test
    void creationCarriesTheStateAfterAndDeletionTheStateBefore() {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT))).thenReturn(Optional.of(state("name", "New")));

        // состояния до нет — сущность создана этим запросом
        assertThat(changes.details(request, "POST", "project", PROJECT.toString(), PROJECT, true))
                .isEqualTo(Map.of("created", state("name", "New")));

        MockHttpServletRequest deleting = new MockHttpServletRequest();
        deleting.setAttribute(BEFORE, state("name", "Old"));
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT))).thenReturn(Optional.empty());

        assertThat(changes.details(deleting, "DELETE", "project", PROJECT.toString(), PROJECT, true))
                .isEqualTo(Map.of("deleted", true, "before", state("name", "Old")));
    }

    @Test
    void nothingToShowGivesNoDetails() {
        when(projections.tracked("project")).thenReturn(true);
        // состояние до не прочитано, после — тоже нет: менять было нечего
        when(projections.read(anyString(), any(), any())).thenReturn(Optional.empty());

        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, true)).isNull();
        // unchanged state
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT))).thenReturn(
                Optional.of(state("name", "Same")), Optional.of(state("name", "Same")));
        request.setAttribute(BEFORE, state("name", "Same"));
        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, true)).isNull();
    }

    @Test
    void successfulRequestThatLeftTheStateIntactIsReportedAsSuch() {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT))).thenReturn(
                Optional.of(state("name", "Same")), Optional.of(state("name", "Same")));
        request.setAttribute(BEFORE, state("name", "Same"));

        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, true)).isNull();
        assertThat(changes.changedNothing(request)).isTrue();
        assertThat(changes.existedBefore(request)).isTrue();
        // состояния до нет — сущность создана, а не оставлена как была
        MockHttpServletRequest creating = new MockHttpServletRequest();
        assertThat(changes.details(creating, "PATCH", "project", PROJECT.toString(), PROJECT, true))
                .isEqualTo(Map.of("created", state("name", "Same")));
        assertThat(changes.changedNothing(creating)).isFalse();
        assertThat(changes.existedBefore(creating)).isFalse();
    }

    @Test
    void replacementOfWhatTheJournalDoesNotKeepIsWrittenAsAFact() {
        request.setAttribute(BEFORE, state("name", "Provider", "_compare.key_replaced", "digest-1"));
        when(projections.tracked("scm_provider")).thenReturn(true);
        when(projections.read(eq("scm_provider"), eq(PROJECT), isNull()))
                .thenReturn(Optional.of(state("name", "Provider", "_compare.key_replaced", "digest-2")));

        Map<String, Object> details = changes.details(request, "PATCH", "scm_provider", PROJECT.toString(), null, true);

        assertThat(details).isEqualTo(Map.of("key_replaced", true));
        assertThat(details.toString()).doesNotContain("digest");
        assertThat(changes.changedNothing(request)).isFalse();
    }

    @Test
    void statesOfCreationAndDeletionDoNotKeepCompareValues() {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), eq(PROJECT), eq(PROJECT)))
                .thenReturn(Optional.of(state("name", "New", "_compare.key_replaced", "digest-1")));

        assertThat(changes.details(request, "POST", "project", PROJECT.toString(), PROJECT, true))
                .isEqualTo(Map.of("created", state("name", "New")));
        // то же состояние у существовавшей сущности: ничего не изменилось
        request.setAttribute(BEFORE, state("name", "New", "_compare.key_replaced", "digest-1"));
        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, true)).isNull();
        assertThat(changes.changedNothing(request)).isTrue();

        MockHttpServletRequest deleting = new MockHttpServletRequest();
        deleting.setAttribute(BEFORE, state("name", "Old", "_compare.key_replaced", "digest-0"));
        assertThat(changes.removedCatalogueDraft(deleting))
                .isEqualTo(Map.of("deleted", true, "before", state("name", "Old")));
        assertThat(changes.titleBefore(deleting, "project")).isEqualTo("Old");
        assertThat(changes.removedCatalogueDraft(new MockHttpServletRequest())).isNull();
    }

    @Test
    void failedOperationAndUntrackedEntityReadNothing() {
        when(projections.tracked("project")).thenReturn(true);

        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, false)).isNull();
        assertThat(changes.details(request, "PATCH", "assistant_conversation", "1", null, true)).isNull();
        changes.captureBefore(request, "/api/assistant/conversations/{id}/chat");

        verify(projections, never()).read(anyString(), any(), any());
    }

    @Test
    void lookupFailureNeverBreaksTheEvent() {
        when(projections.tracked("project")).thenReturn(true);
        when(projections.read(eq("project"), any(), any())).thenThrow(new IllegalStateException("db down"));
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("projectId", PROJECT.toString()));

        changes.captureBefore(request, PATTERN);

        assertThat(changes.details(request, "PATCH", "project", PROJECT.toString(), PROJECT, true)).isNull();
    }

    @Test
    void diffIsCappedAndSaysSo() {
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        for (int i = 0; i < 60; i++) {
            before.put("field" + i, i);
            after.put("field" + i, -i);
        }

        Map<String, Object> diff = ActivityEntityChanges.diff(before, after);

        assertThat(diff).hasSize(51).containsKey("_truncated");
    }

    @Test
    void stateBeforeIsKeptOnTheRequestForTheRecordAfterTheResponse() {
        UUID server = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String pattern = "/api/projects/{projectId}/mcp-servers/{id}";
        when(projections.tracked("mcp_server")).thenReturn(true);
        when(projections.read(eq("mcp_server"), eq(server), eq(PROJECT))).thenReturn(Optional.of(state("enabled", true)));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                Map.of("projectId", PROJECT.toString(), "id", server.toString()));

        changes.captureBefore(request, pattern);

        assertThat(request.getAttribute(BEFORE)).isEqualTo(state("enabled", true));
    }

    @Test
    void catalogueEntrySaveCarriesTheStateBeforeIntoTheDifference() {
        String pattern = "/api/flows/{flowId}/save";
        when(projections.readCatalogueEntry("flow", "feature-to-pr")).thenReturn(
                Optional.of(state("name", "Feature", "risk_level", "low", "_compare.content_changed", "digest-1")),
                Optional.of(state("name", "Feature", "risk_level", "high", "_compare.content_changed", "digest-2")));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("flowId", "feature-to-pr"));

        changes.captureBefore(request, pattern);

        // было — стало по параметрам, содержимое — только фактом замены
        assertThat(changes.details(request, "POST", "flow", "feature-to-pr", null, true))
                .isEqualTo(Map.of("changes", Map.of("risk_level", Map.of("old", "low", "new", "high")),
                        "content_changed", true));
        verify(projections, never()).read(any(), any(), any());
    }

    @Test
    void newCatalogueEntryCarriesTheStateAfterWithoutItsContent() {
        String pattern = "/api/skills/{skillId}/save";
        when(projections.readCatalogueEntry("skill", "review"))
                .thenReturn(Optional.empty(), Optional.of(state("name", "Review", "skill_kind", "review",
                        "_compare.content_changed", "digest")));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("skillId", "review"));

        changes.captureBefore(request, pattern);

        assertThat(changes.details(request, "POST", "skill", "review", null, true))
                .isEqualTo(Map.of("created", Map.of("name", "Review", "skill_kind", "review")));
    }

    @Test
    void decisionAboutACatalogueVersionDoesNotReadTheEntry() {
        String pattern = "/api/flows/{flowId}/versions/{version}/approve";
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                Map.of("flowId", "f-1", "version", "1.0"));

        changes.captureBefore(request, pattern);

        verify(projections, never()).readCatalogueEntry(any(), any());
        assertThat(changes.details(request, "POST", "flow", "f-1", null, true)).isNull();
    }

    private static Map<String, Object> state(Object... keyValues) {
        Map<String, Object> state = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            state.put((String) keyValues[i], keyValues[i + 1]);
        }
        return state;
    }
}

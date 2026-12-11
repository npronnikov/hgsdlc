package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityRoutesTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/auth/login|SKIP",
            "POST|/api/auth/logout|SKIP",
            "PATCH|/api/admin/users/{userId}|SKIP",
            "PATCH|/api/settings/user-activity/assistant|SKIP",
            "POST|/api/settings/api-keys|SKIP",
            "POST|/api/run-schedules/{id}/trigger|SKIP",
            "POST|/api/run-schedules/{scheduleId}/trigger|SKIP",
            "POST|/api/assistant/conversations/{id}/chat|ASSISTANT_REQUEST",
            "POST|/api/assistant/conversations/{id}/chat/stream|ASSISTANT_REQUEST",
            "POST|/api/assistant/proposals/{id}/decide|ASSISTANT_DECIDED",
            "POST|/api/projects/{projectId}/external-gates/adapters|SKIP",
            "PUT|/api/projects/{projectId}/external-gates/adapters/{id}|SKIP",
            "POST|/api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate|SKIP",
            "DELETE|/api/projects/{projectId}/external-gates/adapters/{id}|MUTATION",
            "PUT|/api/settings/runtime|SETTINGS",
            "POST|/api/settings/scm-providers|SETTINGS",
            "POST|/api/runs|MUTATION"
    })
    void routeTableClassifiesRequests(String method, String pattern, UserActivityRoutes.Kind expected) {
        assertThat(UserActivityRoutes.classify(method, pattern)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/projects|projects.create",
            "PUT|/api/projects/{id}|projects.update",
            "PATCH|/api/projects/{id}|projects.update",
            "DELETE|/api/projects/{id}|projects.delete",
            "POST|/api/run-schedules/{id}/pause|run_schedules.pause",
            "POST|/api/runs/{runId}/cancel|runs.cancel",
            "POST|/api/projects/{projectId}/runs|projects.runs",
            "PUT|/api/projects/{id}/settings|projects.settings",
            "POST|/api/external/v1/projects/{projectId}/runs|projects.runs",
            "POST|/api/assistant/conversations|assistant.conversations.create"
    })
    void actionNameIsDerivedFromMethodAndPath(String method, String pattern, String expected) {
        assertThat(UserActivityRoutes.action(method, pattern)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/run-schedules/{id}/pause|run_schedule",
            "/api/projects/{id}|project",
            "/api/projects/{projectId}|project",
            "/api/projects/{projectId}/mcp-servers/{id}|mcp_server",
            "/api/projects/{projectId}/webhooks/outbound|outbound_webhook",
            "/api/projects/{projectId}/launch-profiles|launch_profile",
            "/api/projects/{projectId}/launch-profiles/{profileId}/runs|run",
            "/api/projects/{projectId}/runs|run",
            "/api/projects/{projectId}/rules|project",
            "/api/external/v1/runs/launch|run",
            "/api/projects/{projectId}/archive|project",
            "/api/settings/mcp-servers/{id}|mcp_server",
            "/api/assistant/conversations/{id}/chat|conversation",
            "/api/catalog/entries/{id}|entry"
    })
    void entityTypeIsFirstPathSegmentSingularized(String pattern, String expected) {
        assertThat(UserActivityRoutes.entityType(pattern)).isEqualTo(expected);
    }

    @Test
    void entityIdIsTheLastPathVariableExceptProjectId() {
        Map<String, String> variables = Map.of("projectId", "p-1", "id", "a-2");

        assertThat(UserActivityRoutes.entityId(variables)).isEqualTo("a-2");
        assertThat(UserActivityRoutes.projectId(variables)).isEqualTo("p-1");
        assertThat(UserActivityRoutes.entityId(Map.of("projectId", "p-1"))).isNull();
    }

    @Test
    void safeMethodsAreNotMutations() {
        assertThat(UserActivityRoutes.isMutating("GET")).isFalse();
        assertThat(UserActivityRoutes.isMutating("HEAD")).isFalse();
        assertThat(UserActivityRoutes.isMutating("POST")).isTrue();
        assertThat(UserActivityRoutes.isMutating("DELETE")).isTrue();
    }

    @Test
    void unknownPatternIsSkipped() {
        assertThat(UserActivityRoutes.classify("POST", null)).isEqualTo(UserActivityRoutes.Kind.SKIP);
    }

    @Test
    void projectIdIsTheEntityIdOfTheProjectItself() {
        assertThat(UserActivityRoutes.entityId("/api/projects/{projectId}", Map.of("projectId", "p-1"))).isEqualTo("p-1");
        assertThat(UserActivityRoutes.entityId("/api/projects/{projectId}/mcp-servers",
                Map.of("projectId", "p-1"))).isNull();
        assertThat(UserActivityRoutes.entityId("/api/run-schedules/{scheduleId}", Map.of("scheduleId", "s-1")))
                .isEqualTo("s-1");
    }

    @Test
    void shapeIgnoresTheNamesOfPathVariables() {
        assertThat(UserActivityRoutes.shape("/api/run-schedules/{scheduleId}/trigger"))
                .isEqualTo("run-schedules/{}/trigger");
        assertThat(UserActivityRoutes.shape("/api/run-schedules/{id}/trigger"))
                .isEqualTo("run-schedules/{}/trigger");
    }
}

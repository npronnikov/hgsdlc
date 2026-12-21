package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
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
            "PUT|/api/settings/first-run/model|SETTINGS",
            "POST|/api/runs|MUTATION",
            "POST|/api/runtime/server-state/workers/drain|WORKER_OPERATION",
            "POST|/api/runtime/server-state/workers/shutdown|WORKER_OPERATION",
            "POST|/api/runtime/server-state/workers/recovery/confirm|WORKER_OPERATION"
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
            "POST|/api/assistant/conversations|assistant.conversations.create",
            "PUT|/api/settings/first-run/model|settings.first_run.model.update",
            "POST|/api/runtime/server-state/workers/drain|runtime.server_state.workers.drain",
            "POST|/api/runtime/server-state/workers/shutdown|runtime.server_state.workers.shutdown",
            "POST|/api/runtime/server-state/workers/recovery/confirm|runtime.server_state.workers.recovery.confirm"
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

    /** Состояние рабочих узлов, метрик и системных задач читается как раздел администрирования — как и настройки. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runtime/server-state/workers|workers",
            "/api/runtime/server-state/metrics|metrics",
            "/api/settings/jobs|jobs",
            "/api/settings/first-run|first-run"
    })
    void workerAndJobStateIsReadAsAnAdministrationSection(String pattern, String section) {
        assertThat(UserActivityRoutes.classify("GET", pattern)).isEqualTo(UserActivityRoutes.Kind.SKIP);
        assertThat(UserActivityRoutes.isView("GET", pattern)).isTrue();
        assertThat(UserActivityRoutes.viewKind(pattern)).isEqualTo("admin_section");
        assertThat(UserActivityRoutes.viewSection(pattern)).isEqualTo(section);
        assertThat(UserActivityRoutes.viewAction("GET", pattern)).isEqualTo(
                pattern.substring("/api/".length()).replace('/', '.').replace('-', '_') + ".get");
    }

    @Test
    void workerCommandIsRecognisedOnlyAsAMutation() {
        assertThat(UserActivityRoutes.isWorkerOperation("POST", "/api/runtime/server-state/workers/drain")).isTrue();
        assertThat(UserActivityRoutes.isWorkerOperation("GET", "/api/runtime/server-state/workers/drain")).isFalse();
        assertThat(UserActivityRoutes.isWorkerOperation("POST", "/api/runtime/server-state/workers")).isFalse();
        assertThat(UserActivityRoutes.isWorkerOperation("POST", null)).isFalse();
    }

    @Test
    void failedCreationRefersToWhatThePathNames() {
        assertThat(UserActivityRoutes.createdFrom("/api/projects/{projectId}/launch-profiles/{profileId}/runs"))
                .isEqualTo("launch_profile");
        assertThat(UserActivityRoutes.createdFrom("/api/runs")).isNull();
        assertThat(UserActivityRoutes.createdFrom("/api/projects/{projectId}/runs")).isNull();
    }

    @Test
    void entityIdIsTheLastPathVariableExceptProjectId() {
        Map<String, String> variables = Map.of("projectId", "p-1", "id", "a-2");

        assertThat(UserActivityRoutes.entityId(variables)).isEqualTo("a-2");
        assertThat(UserActivityRoutes.projectId(variables)).isEqualTo("p-1");
        assertThat(UserActivityRoutes.entityId(Map.of("projectId", "p-1"))).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // создан|существовала до запроса
            "created|false|projects.launch_profiles.create",
            "changes|true|projects.launch_profiles.update",
            "|true|projects.launch_profiles.update",
            "|false|projects.launch_profiles.create"
    })
    void launchProfileSaveTellsCreationFromUpdate(String details, boolean existedBefore, String expected) {
        Map<String, Object> change = details == null || details.isEmpty() ? null
                : switch (details) {
                    case "created" -> Map.of("created", Map.of("name", "night-build"));
                    default -> Map.of("changes", Map.of("gate_mode", Map.of("old", "a", "new", "b")));
                };

        assertThat(UserActivityRoutes.namedAction("PUT", "/api/projects/{projectId}/launch-profiles",
                "projects.launch_profiles", change, existedBefore)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "PATCH|/api/projects/{projectId}/mcp-servers/{id}/enabled|true|projects.mcp_servers.enable",
            "PATCH|/api/projects/{projectId}/mcp-servers/{id}/enabled|false|projects.mcp_servers.disable",
            "PATCH|/api/settings/mcp-servers/{id}/enabled|true|settings.mcp_servers.enable",
            "PATCH|/api/settings/mcp-servers/{id}/enabled|false|settings.mcp_servers.disable",
            "PUT|/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access|true|"
                    + "projects.launch_profiles.product_owner_access.grant",
            "PUT|/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access|false|"
                    + "projects.launch_profiles.product_owner_access.revoke"
    })
    void oppositeOperationsOfOneRouteGetDistinctNames(String method, String pattern, String after, String expected) {
        String action = UserActivityRoutes.action(method, pattern);
        String field = pattern.endsWith("/enabled") ? "enabled" : "shared_with_product_owner";
        Map<String, Object> change = Map.of("changes", Map.of(field,
                Map.of("old", !Boolean.parseBoolean(after), "new", Boolean.parseBoolean(after))));

        assertThat(UserActivityRoutes.namedAction(method, pattern, action, change, true)).isEqualTo(expected);
        // без разницы состояний (отказ, ошибка) имя остаётся именем маршрута
        assertThat(UserActivityRoutes.namedAction(method, pattern, action, null, true)).isEqualTo(action);
    }

    @Test
    void projectMcpServerCreationIsNamedUnlikeTheCollection() {
        assertThat(UserActivityRoutes.namedAction("POST", "/api/projects/{projectId}/mcp-servers",
                "projects.mcp_servers", Map.of("created", Map.of()), false)).isEqualTo("projects.mcp_servers.create");
    }

    @Test
    void settingsSectionIsTheFirstSegmentOfTheSettingsRoute() {
        assertThat(UserActivityRoutes.settingsSection("/api/settings/mcp-servers/{id}")).isEqualTo("mcp-servers");
        assertThat(UserActivityRoutes.settingsSection("/api/settings/catalog/repair")).isEqualTo("catalog");
        assertThat(UserActivityRoutes.settingsSection("/api/settings/runtime")).isEqualTo("runtime");
    }

    @Test
    void catalogueVersionIsADetailWhileTheEntryIsTheObject() {
        assertThat(UserActivityRoutes.entityId(Map.of("skillId", "skill-1", "version", "0.1"))).isEqualTo("skill-1");
        assertThat(UserActivityRoutes.entityId(Map.of("projectId", "p", "id", "x", "version", "1"))).isEqualTo("x");
        assertThat(UserActivityRoutes.isCatalogueDraftDeletion("DELETE", "/api/skills/{skillId}/versions/{version}/draft"))
                .isTrue();
        assertThat(UserActivityRoutes.isCatalogueDraftDeletion("DELETE", "/api/skills/{skillId}/versions/{version}/approve"))
                .isFalse();
        assertThat(UserActivityRoutes.isCatalogueDraftDeletion("POST", "/api/skills/{skillId}/versions/{version}/draft"))
                .isFalse();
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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runs/{runId}/audit|GET|log|audit",
            "/api/runs/{runId}/audit/{eventId}|GET|log|audit",
            "/api/runs/{runId}/file/raw|GET|log|file",
            "/api/runs/{runId}/nodes/{nodeExecutionId}/log|GET|log|log",
            "/api/runs/{runId}/artifacts|GET|log|artifacts",
            "/api/gates/{gateId}/chat/models|GET|log|chat",
            "/api/runtime/gates/{gateId}/review|GET|log|review",
            "/api/assistant/conversations/{id}/messages|GET|log|messages",
            "/api/app-logs/stream|GET|log|app-logs",
            "/api/settings/runtime|GET|admin_section|runtime",
            "/api/runtime/server-state/metrics|GET|admin_section|metrics",
            "/api/admin/teams|GET|admin_section|teams",
            "/api/projects/{projectId}/rules|GET|resource|rules",
            "/api/projects/{projectId}/launch-profiles|GET|resource|launch-profiles",
            "/api/assistant/events|GET|-|-",
            "/api/user-activity/summary|GET|-|-"
    })
    void viewKindAndSectionFollowTheRouteTableNotTheLastSegment(String pattern, String method,
                                                                 String kind, String section) {
        boolean view = UserActivityRoutes.isView(method, pattern);
        if (kind.equals("-")) {
            assertThat(view).isFalse();
            return;
        }
        assertThat(view).isTrue();
        assertThat(UserActivityRoutes.viewKind(pattern)).isEqualTo(kind);
        assertThat(UserActivityRoutes.viewSection(pattern)).isEqualTo(section);
    }

    @Test
    void readThroughPostsAreViewsAndOtherPostsAreNot() {
        assertThat(UserActivityRoutes.isReadThrough("POST", "/api/flows/validate")).isTrue();
        assertThat(UserActivityRoutes.isReadThrough("POST", "/api/projects/{projectId}/mcp-servers/render-preview")).isTrue();
        assertThat(UserActivityRoutes.isReadThrough("POST", "/api/settings/mcp-servers/render-preview")).isTrue();
        assertThat(UserActivityRoutes.isReadThrough("PUT", "/api/flows/validate")).isFalse();
        assertThat(UserActivityRoutes.isReadThrough("POST", "/api/flows/{flowId}/save")).isFalse();
    }

    /** Проверки перед запуском и чтение файла навыка — чтения, которым нужно тело: они не создают сущность. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runs/model-preflight|POST|runs.model_preflight|model-preflight|model_preflight",
            "/api/runs/mcp-preflight|POST|runs.mcp_preflight|mcp-preflight|mcp_preflight",
            "/api/skills/{skillId}/versions/{version}/files/content|POST|skills.versions.files.content|file|skill"
    })
    void preflightChecksAndCatalogueFileReadsAreViewsNotCreations(String pattern, String method, String action,
                                                                 String section, String entityType) {
        assertThat(UserActivityRoutes.isReadThrough(method, pattern)).isTrue();
        assertThat(UserActivityRoutes.viewAction(method, pattern)).isEqualTo(action);
        assertThat(UserActivityRoutes.viewKind(pattern)).isEqualTo(section.equals("file") ? "log" : "resource");
        assertThat(UserActivityRoutes.viewSection(pattern)).isEqualTo(section);
        assertThat(UserActivityRoutes.entityType(pattern)).isEqualTo(entityType);
    }

    /** {@code processes → process}: у слов на -ess во множественном числе удваивается s, отбрасывается только «es». */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "processes|process",
            "addresses|address",
            "classes|class",
            "cases|case",
            "changes|change",
            "activities|activity",
            "categories|category",
            "runs|run",
            "run_schedules|run_schedule",
            "process|process",
            "address|address"
    })
    void entityTypeDropsThePluralEndingWithoutCuttingTheWord(String plural, String expected) {
        assertThat(UserActivityRoutes.entityType("/api/runtime/acp/" + plural)).isEqualTo(expected);
    }

    @Test
    void shapeIgnoresTheNamesOfPathVariables() {
        assertThat(UserActivityRoutes.shape("/api/run-schedules/{scheduleId}/trigger"))
                .isEqualTo("run-schedules/{}/trigger");
        assertThat(UserActivityRoutes.shape("/api/run-schedules/{id}/trigger"))
                .isEqualTo("run-schedules/{}/trigger");
    }
}

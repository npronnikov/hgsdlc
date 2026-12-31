package ru.hgd.sdlc.adapters.http.useractivity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityRoutesTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|runs/launch|runs.launch.create",
            "POST|gates/{gateId}/submit-input|gates.submit_input",
            "POST|gates/{gateId}/answer-clarification|gates.answer_clarification",
            "POST|gates/{gateId}/approve|gates.approve",
            "POST|gates/{gateId}/request-rework|gates.request_rework",
            "POST|gates/{gateId}/start-review|runtime.gates.start_review",
            "POST|gates/{gateId}/review-decision|runtime.gates.review_decision",
            "POST|gates/{gateId}/review-comments|runtime.gates.review_comments",
            "GET|gates/{gateId}/review-comments|runtime.gates.review_comments",
            "GET|gates/{gateId}/changes|gates.changes",
            "GET|gates/{gateId}/diff|gates.diff",
            "GET|gates/{gateId}/artifacts/{artifactVersionId}/download|gates.artifacts.download",
            "GET|gates/{gateId}|gates.get",
            "GET|runs/{runId}/events|runs.events",
            "GET|runs/{runId}/nodes/{nodeExecutionId}/log|runs.nodes.log"
    })
    void externalViewsAndCommandsReuseTheProductAction(String method, String suffix, String action) {
        var route = "/api/external/v1/" + suffix;
        var decision = UserActivityRoutes.decide(method, route);
        assertThat(decision.action()).isEqualTo(action);
        assertThat(decision.journaled()).isTrue();
        assertThat(decision.exclusion()).isNull();
        assertThat(decision.view()).isEqualTo(method.equals("GET"));
        if (decision.view()) {
            assertThat(UserActivityRoutes.isView("HEAD", route)).isTrue();
            assertThat(UserActivityRoutes.viewExclusion(route)).isNull();
        } else {
            assertThat(decision.kind()).isEqualTo(UserActivityRoutes.Kind.MUTATION);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "projects|" + UserActivityRoutes.NOT_VIEW_LIST,
            "flows|" + UserActivityRoutes.NOT_VIEW_LIST,
            "skills|" + UserActivityRoutes.NOT_VIEW_LIST,
            "subagents|" + UserActivityRoutes.NOT_VIEW_LIST,
            "rules|" + UserActivityRoutes.NOT_VIEW_LIST,
            "projects/{projectId}/runs|" + UserActivityRoutes.NOT_VIEW_LIST,
            "gates/inbox|" + UserActivityRoutes.NOT_VIEW_LIST,
            "runs/{runId}|" + UserActivityRoutes.NOT_VIEW_POLLED
    })
    void externalListingsAndPolledStatusHaveExclusions(String suffix, String reason) {
        var route = "/api/external/v1/" + suffix;
        var decision = UserActivityRoutes.decide("GET", route);
        assertThat(decision.exclusion()).isEqualTo(reason);
        assertThat(decision.journaled()).isFalse();
        assertThat(decision.action()).isNull();
    }

    @Test
    void externalContentReadsPreserveUiPollingPolicyAndSelectGateAsArtifactParent() {
        for (String pattern : java.util.List.of("gates/{gateId}", "runs/{runId}/nodes/{nodeExecutionId}/log")) {
            assertThat(UserActivityRoutes.decide("GET", "/api/" + pattern).view()).isFalse();
            assertThat(UserActivityRoutes.viewKind("/api/external/v1/" + pattern)).isEqualTo("log");
        }
        var artifact = "/api/external/v1/gates/{gateId}/artifacts/{artifactVersionId}/download";
        assertThat(UserActivityRoutes.entityType(artifact)).isEqualTo("gate");
        assertThat(UserActivityRoutes.entityId(artifact, Map.of("gateId", "g", "artifactVersionId", "a"))).isEqualTo("g");
    }


    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/auth/login|AUTH_LOGIN",
            "POST|/api/auth/logout|AUTH_LOGOUT",
            "GET|/api/auth/login|SKIP",
            "PATCH|/api/admin/users/{userId}|MUTATION",
            "POST|/api/admin/users|MUTATION",
            "PATCH|/api/settings/user-activity/assistant|SKIP",
            "POST|/api/settings/api-keys|SETTINGS",
            "POST|/api/run-schedules/{id}/trigger|MUTATION",
            "POST|/api/run-schedules/{scheduleId}/trigger|MUTATION",
            "POST|/api/assistant/conversations/{id}/chat|ASSISTANT_REQUEST",
            "POST|/api/assistant/conversations/{id}/chat/stream|ASSISTANT_REQUEST",
            "POST|/api/assistant/proposals/{id}/decide|ASSISTANT_DECIDED",
            "POST|/api/projects/{projectId}/external-gates/adapters|MUTATION",
            "PUT|/api/projects/{projectId}/external-gates/adapters/{id}|MUTATION",
            "POST|/api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate|MUTATION",
            "DELETE|/api/projects/{projectId}/external-gates/adapters/{id}|MUTATION",
            "PUT|/api/settings/runtime|SETTINGS",
            "POST|/api/settings/scm-providers|SETTINGS",
            "PUT|/api/settings/first-run/model|SETTINGS",
            "POST|/api/runs|MUTATION",
            "POST|/api/runtime/server-state/workers/drain|WORKER_OPERATION",
            "POST|/api/runtime/server-state/workers/shutdown|WORKER_OPERATION",
            "POST|/api/runtime/server-state/workers/recovery/confirm|WORKER_OPERATION",
            "GET|/api/user-activity|JOURNAL_ACCESS",
            "GET|/api/user-activity/{eventId}|JOURNAL_ACCESS",
            "GET|/api/user-activity/actors|JOURNAL_ACCESS",
            "GET|/api/user-activity/summary|SKIP",
            "GET|/api/user-activity/export|SKIP"
    })
    void routeTableClassifiesRequests(String method, String pattern, UserActivityRoutes.Kind expected) {
        assertThat(UserActivityRoutes.classify(method, pattern)).isEqualTo(expected);
    }

    /** Карточка записи и субъекты журнала — доступ к записям, а не просмотр ресурса: у обоих причина «своё правило журнала». */
    @Test
    void cardAndActorsOfTheJournalAreNotViewsAndFollowTheJournalsOwnRule() {
        for (String shape : java.util.List.of(UserActivityRoutes.JOURNAL_CARD, UserActivityRoutes.JOURNAL_ACTORS)) {
            assertThat(UserActivityRoutes.isView("GET", "/api/" + shape)).isFalse();
            assertThat(UserActivityRoutes.viewExclusion("/api/" + shape)).isEqualTo(UserActivityRoutes.NOT_VIEW_JOURNAL);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "POST|/api/projects|projects.create",
            "PUT|/api/projects/{id}|projects.update",
            "PATCH|/api/projects/{id}|projects.update",
            "DELETE|/api/projects/{id}|projects.delete",
            "POST|/api/run-schedules/{id}/pause|run_schedules.pause",
            "POST|/api/run-schedules/{scheduleId}/trigger|run_schedules.trigger",
            "POST|/api/runs/{runId}/cancel|runs.cancel",
            "POST|/api/runs/purge|runs.purge",
            "POST|/api/projects/{projectId}/external-gates/adapters/{adapterId}/callback-token/rotate|projects.external_gates.adapters.callback_token.rotate",
            "PUT|/api/projects/{projectId}/publication-templates|projects.publication_templates.update",
            "DELETE|/api/projects/{projectId}/publication-templates|projects.publication_templates.reset",
            "GET|/api/projects/{projectId}/publication-templates|projects.publication_templates",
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

    /** Списки, опрашиваемое состояние и служебное чтение журнал не пишет — у каждого названа причина. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "runtime/server-state/workers|" + UserActivityRoutes.NOT_VIEW_LIST,
            "runtime/server-state/metrics|" + UserActivityRoutes.NOT_VIEW_LIST,
            "settings/jobs|" + UserActivityRoutes.NOT_VIEW_LIST,
            "settings/first-run|" + UserActivityRoutes.NOT_VIEW_SERVICE,
            "runs/{}|" + UserActivityRoutes.NOT_VIEW_POLLED,
            "runs/{}/nodes/{}/log|" + UserActivityRoutes.NOT_VIEW_POLLED,
            "events/runs|" + UserActivityRoutes.NOT_VIEW_POLLED,
            "projects|" + UserActivityRoutes.NOT_VIEW_LIST,
            "user-activity/summary|" + UserActivityRoutes.NOT_VIEW_JOURNAL,
            "health|" + UserActivityRoutes.NOT_VIEW_SERVICE
    })
    void readOutsideTheViewListIsNotAViewAndNamesItsReason(String shape, String reason) {
        assertThat(UserActivityRoutes.classify("GET", "/api/" + shape)).isEqualTo(UserActivityRoutes.Kind.SKIP);
        assertThat(UserActivityRoutes.isView("GET", "/api/" + shape)).isFalse();
        assertThat(UserActivityRoutes.viewExclusion("/api/" + shape)).isEqualTo(reason);
    }

    /** Новое чтение никем не классифицировано: тест покрытия не пройдёт, пока его не отнесут к одной из таблиц. */
    @Test
    void unclassifiedReadHasNoReason() {
        assertThat(UserActivityRoutes.viewExclusion("/api/catalog/entries/{}")).isNull();
        assertThat(UserActivityRoutes.viewExclusion(null)).isNull();
        assertThat(UserActivityRoutes.viewExclusion("/internal/worker/runs")).isNull();
    }

    /** Просмотр — только GET и HEAD по маршруту из списка; список и исключения не пересекаются. */
    @Test
    void viewListAndExclusionsAreDisjointAndOnlyGetOrHeadAreViews() {
        assertThat(UserActivityRoutes.VIEW_ROUTES).isNotEmpty().doesNotContainAnyElementsOf(
                UserActivityRoutes.viewExclusions().keySet());
        for (String shape : UserActivityRoutes.VIEW_ROUTES) {
            assertThat(UserActivityRoutes.isView("GET", "/api/" + shape)).as(shape).isTrue();
            assertThat(UserActivityRoutes.isView("HEAD", "/api/" + shape)).as(shape).isTrue();
            assertThat(UserActivityRoutes.isView("POST", "/api/" + shape)).as(shape).isFalse();
            assertThat(UserActivityRoutes.isView("OPTIONS", "/api/" + shape)).as(shape).isFalse();
        }
        assertThat(UserActivityRoutes.isView("GET", null)).isFalse();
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
            // версия, от которой сохраняют: нет — создание, есть — изменение
            "none|projects.launch_profiles.create",
            "0|projects.launch_profiles.create",
            "3|projects.launch_profiles.update"
    })
    void launchProfileSaveTellsCreationFromUpdate(String version, String expected) {
        Map<String, Object> facts = "none".equals(version) ? Map.of()
                : Map.of("expected_resource_version", Long.parseLong(version));

        assertThat(UserActivityRoutes.namedAction("PUT", "/api/projects/{projectId}/launch-profiles",
                "projects.launch_profiles", facts)).isEqualTo(expected);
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
        Map<String, Object> facts = Map.of(field, Boolean.parseBoolean(after));

        assertThat(UserActivityRoutes.namedAction(method, pattern, action, facts)).isEqualTo(expected);
        // тело не прочитано (отказ до службы, ошибка): имя остаётся именем маршрута
        assertThat(UserActivityRoutes.namedAction(method, pattern, action, null)).isEqualTo(action);
    }

    @Test
    void projectMcpServerCreationIsNamedUnlikeTheCollection() {
        assertThat(UserActivityRoutes.namedAction("POST", "/api/projects/{projectId}/mcp-servers",
                "projects.mcp_servers", Map.of())).isEqualTo("projects.mcp_servers.create");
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

    /** Ручной запуск расписания — команда: узнаётся отдельно от прочих изменений со службой за успехом. */
    @Test
    void scheduleTriggerIsACommandOfTheInterceptor() {
        assertThat(UserActivityRoutes.isScheduleTrigger("POST", "/api/run-schedules/{id}/trigger")).isTrue();
        assertThat(UserActivityRoutes.isScheduleTrigger("POST", "/api/run-schedules/{id}/pause")).isFalse();
        assertThat(UserActivityRoutes.isScheduleTrigger("GET", "/api/run-schedules/{id}/trigger")).isFalse();
    }

    /** Изменение учётных записей и ключей API — обычные перехваченные мутации: успех и неудачу пишет перехватчик. */
    @Test
    void accountAndApiKeyChangesAreOrdinaryInterceptedMutations() {
        for (String[] route : new String[][]{{"POST", "/api/admin/users"}, {"PATCH", "/api/admin/users/{userId}"},
                {"DELETE", "/api/admin/users/{userId}"}}) {
            assertThat(UserActivityRoutes.classify(route[0], route[1])).isEqualTo(UserActivityRoutes.Kind.MUTATION);
        }
        assertThat(UserActivityRoutes.classify("POST", "/api/settings/api-keys")).isEqualTo(UserActivityRoutes.Kind.SETTINGS);
        assertThat(UserActivityRoutes.classify("DELETE", "/api/settings/api-keys/{id}")).isEqualTo(UserActivityRoutes.Kind.SETTINGS);
    }

    /** Вход и выход по паролю узнаются только как POST; остальное под {@code /api/auth} журнал не ведёт. */
    @Test
    void onlyPasswordLoginAndLogoutAreAuthEvents() {
        assertThat(UserActivityRoutes.isAuth("POST", "/api/auth/login")).isTrue();
        assertThat(UserActivityRoutes.isAuth("POST", "/api/auth/logout")).isTrue();
        assertThat(UserActivityRoutes.isAuth("GET", "/api/auth/login")).isFalse();
        assertThat(UserActivityRoutes.isAuth("POST", "/api/auth/me")).isFalse();
        assertThat(UserActivityRoutes.isAuth("POST", "/api/auth/config")).isFalse();
        assertThat(UserActivityRoutes.isAuth("POST", "/api/auth/role-catalog")).isFalse();
        assertThat(UserActivityRoutes.isAuth("POST", null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runs|true", "/api/projects/{projectId}/runs|true",
            "/api/projects/{projectId}/launch-profiles/{profileId}/runs|true", "/api/external/v1/runs/launch|true",
            "/api/run-schedules|false", "/api/runs/purge|false", "/api/projects/{projectId}/launch-profiles|false"})
    void fourRoutesCreateARun(String pattern, String expected) {
        assertThat(UserActivityRoutes.isRunCreation("POST", pattern)).isEqualTo(Boolean.parseBoolean(expected));
    }

    /** Запуск в пути назван по шаблону: у вложенного маршрута последняя переменная — не запуск. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "runs/{runId}/nodes/{nodeExecutionId}/log|runId", "runs/{runId}/audit/{eventId}|runId",
            "benchmark/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log|id", "runs/{runId}|runId",
            "gates/{gateId}/chat|-", "runs|-"})
    void runOfANestedRouteIsTheVariableAfterRuns(String pattern, String variable) {
        assertThat(UserActivityRoutes.runIdVariable("/api/" + pattern)).isEqualTo(
                "-".equals(variable) ? null : variable);
        Map<String, String> variables = Map.of("runId", "r-1", "id", "r-2", "eventId", "e-1", "caseId", "c-1",
                "evaluationId", "v-1", "nodeExecutionId", "n-1", "gateId", "g-1");
        assertThat(UserActivityRoutes.runId("/api/" + pattern, variables))
                .isEqualTo("-".equals(variable) ? null : variables.get(variable));
    }

    @Test
    void launchProfileIsNamedOnTheRouteThatLaunchesFromIt() {
        assertThat(UserActivityRoutes.launchProfileId("/api/projects/{projectId}/launch-profiles/{profileId}/runs",
                Map.of("projectId", "p-1", "profileId", "lp-2"))).isEqualTo("lp-2");
        assertThat(UserActivityRoutes.launchProfileId("/api/projects/{projectId}/runs",
                Map.of("projectId", "p-1", "profileId", "lp-2"))).isNull();
    }

    /** Подписка на события — поток, который страница держит открытой: не просмотр, журнал его не пишет. */
    @Test
    void eventStreamIsNotAView() {
        assertThat(UserActivityRoutes.isView("GET", "/api/events/runs")).isFalse();
        assertThat(UserActivityRoutes.viewExclusion("/api/events/runs")).isEqualTo(UserActivityRoutes.NOT_VIEW_POLLED);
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

    /** Вид и раздел просмотра следуют таблице маршрутов, а не последнему сегменту; вне списка просмотра — не просмотр. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/runs/{runId}/audit/{}|GET|log|audit",
            "/api/runs/{runId}/file/raw|GET|log|file",
            "/api/runs/{runId}/artifacts|GET|log|artifacts",
            "/api/runs/{runId}/artifacts/{artifactVersionId}/content|GET|log|artifacts",
            "/api/gates/{gateId}/chat|GET|log|chat",
            "/api/runtime/gates/{gateId}/review|GET|log|review",
            "/api/assistant/conversations/{id}/messages|GET|log|messages",
            "/api/benchmark/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log|GET|log|log",
            "/api/app-logs/stream|GET|log|app-logs",
            "/api/skills/{skillId}/versions/{version}/files|GET|log|files",
            "/api/flows/{flowId}|GET|resource|flows",
            "/api/projects/{projectId}|GET|resource|projects",
            "/api/runs/{runId}/diff|GET|log|diff",
            "/api/runs/{runId}/audit|GET|-|-",
            "/api/runs/{runId}/nodes/{nodeExecutionId}/log|GET|-|-",
            "/api/settings/runtime|GET|-|-",
            "/api/admin/teams|GET|-|-",
            "/api/projects/{projectId}/launch-profiles|GET|-|-",
            "/api/assistant/events|GET|-|-",
            "/api/user-activity/summary|GET|-|-"
    })
    void viewKindAndSectionFollowTheRouteTableNotTheLastSegment(String pattern, String method,
                                                                 String kind, String section) {
        boolean view = UserActivityRoutes.isView(method, pattern);
        if (kind.equals("-")) {
            assertThat(view).as(pattern).isFalse();
            assertThat(UserActivityRoutes.viewExclusion(pattern)).as(pattern).isNotNull();
            return;
        }
        assertThat(view).as(pattern).isTrue();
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

    // ---------- одно решение на запрос ----------

    /** Новая команда изменения данных, которой нет в таблице, записывается стандартным событием изменения. */
    @Test
    void newMutationCommandGetsTheStandardEventWithoutBeingListed() {
        UserActivityRoutes.Decision route = UserActivityRoutes.decide("POST", "/api/projects/{projectId}/new-command");

        assertThat(route.journaled()).isTrue();
        assertThat(route.kind()).isEqualTo(UserActivityRoutes.Kind.MUTATION);
        assertThat(route.action()).isEqualTo("projects.new_command");
        assertThat(route.view()).isFalse();
        assertThat(route.exclusion()).isNull();
    }

    /** Просмотр — тоже решение с действием, которое выводит маршрут. */
    @Test
    void viewDecisionCarriesTheActionOfTheRoute() {
        UserActivityRoutes.Decision route = UserActivityRoutes.decide("GET", "/api/projects/{projectId}");

        assertThat(route.journaled()).isTrue();
        assertThat(route.view()).isTrue();
        assertThat(route.action()).isEqualTo("projects.get");
    }

    /** Ранее исключённое чтение остаётся исключённым и называет причину. */
    @Test
    void excludedReadKeepsItsReason() {
        UserActivityRoutes.Decision route = UserActivityRoutes.decide("GET", "/api/runs/{}");

        assertThat(route.journaled()).isFalse();
        assertThat(route.exclusion()).isEqualTo(UserActivityRoutes.NOT_VIEW_POLLED);
    }

    /** Вне /api журнал не стоит: решения о запросе нет. */
    @Test
    void outsideApiThereIsNoDecision() {
        assertThat(UserActivityRoutes.decide("POST", "/internal/worker/runs/wake").journaled()).isFalse();
        assertThat(UserActivityRoutes.decide("GET", null).journaled()).isFalse();
    }

    /** Проверка связи с адаптером — изменение, чей исход называет только тело ответа. */
    @Test
    void connectionTestIsMarkedInTheDecision() {
        assertThat(UserActivityRoutes.decide("POST", "/api/" + UserActivityRoutes.CONNECTION_TEST).connectionTest()).isTrue();
        assertThat(UserActivityRoutes.decide("POST", "/api/projects/{projectId}/external-gates/adapters")
                .connectionTest()).isFalse();
    }
}

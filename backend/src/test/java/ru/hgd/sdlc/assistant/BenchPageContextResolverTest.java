package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.*;
import ru.hgd.sdlc.application.assistant.service.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.*;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BenchPageContextResolverTest {
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final BenchmarkRunService runs = mock(BenchmarkRunService.class);
    final AuthorizationService auth = mock(AuthorizationService.class);
    final BenchmarkDefinitionService definitions = mock(BenchmarkDefinitionService.class);
    final BenchmarkReportService reports = mock(BenchmarkReportService.class);
    final BenchmarkBasketService baskets = mock(BenchmarkBasketService.class);
    final BenchmarkAssistantLogs logs = mock(BenchmarkAssistantLogs.class);
    final BenchmarkJudgeDefaults defaults = new BenchmarkJudgeDefaults(json);
    final BenchPageContextResolver resolver = new BenchPageContextResolver(auth, json, definitions, baskets, defaults, new BenchmarkAssistantRunReader(runs, reports, auth, logs));
    final User user = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.ADMIN).build();
    final UUID projectId = UUID.randomUUID(), runId = UUID.randomUUID(), caseId = UUID.randomUUID(), definitionId = UUID.randomUUID();
    final String caseRoute = "/benchmark/runs/" + runId + "/cases/" + caseId;

    BenchmarkRunService.RunView run() {
        return new BenchmarkRunService.RunView(runId, projectId, UUID.randomUUID(), "ref@1", "candidate@1",
                "OTHER_FLOW", "MANUAL", "COMPLETED", "hash", Instant.EPOCH, null, null, 1,
                Map.of("CUSTOM_VALUE", "must-never-reach-assistant"), List.of("CUSTOM_VALUE"), List.of("repo"), Map.of(), List.of(), definitionId, 1, "model");
    }

    ChatContext context(String route, BenchmarkAssistantContext live) {
        return new ChatContext("Explain", new ChatContext.UiContext(AssistantScreen.BENCHMARK, route, "view", null), List.of(),
                live == null ? List.of() : List.of(new ChatChange(null, null, List.of(), null, null, null, null, live)));
    }

    BenchmarkAssistantContext selection(UUID id) {
        return new BenchmarkAssistantContext(null, null, id == null ? null : id.toString(), "log", null, null, null, List.of());
    }

    BenchmarkReportService.Evaluation evaluation(int attempt, String status) {
        return new BenchmarkReportService.Evaluation(UUID.randomUUID(), caseId, attempt, status, "historic-hash",
                json.createObjectNode().put("correctness", 90), json.createObjectNode().put("verdict", "FAIL"),
                status.equals("VALID") ? List.of() : List.of("invalid judge output"), Instant.EPOCH);
    }

    void arrangeCase(List<BenchmarkReportService.Evaluation> evaluations) {
        when(runs.get(runId)).thenReturn(run());
        var judge = new BenchmarkReportService.JudgeConfig("judge", "model", "historic-instruction", "",
                json.createArrayNode(), json.createArrayNode(), "historic-schema", "", "historic-hash");
        when(reports.get(runId)).thenReturn(new BenchmarkReportService.Report(run(), json.createObjectNode(), null, List.of(), evaluations, judge));
        when(reports.caseDetail(runId, caseId)).thenReturn(new BenchmarkReportService.CaseDetail(null, null, null, null, null, evaluations));
        when(logs.preview(any(), any(), any())).thenReturn(Map.of("truncated", true));
    }

    String body(ChatContext context) {
        return resolver.resolve(AssistantScreen.BENCHMARK, context, user).stream()
                .map(b -> b.source() + ":" + b.body()).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test
    void selectsLatestFailedAttemptWithoutSubstitutingEarlierValidResult() {
        var valid = evaluation(1, "VALID");
        var failed = evaluation(2, "INVALID");
        arrangeCase(List.of(valid, failed));
        var selected = resolver.selection(context(caseRoute, null), user);
        assertEquals(failed, selected.evaluation());
        String data = body(context(caseRoute, null));
        assertTrue(data.contains("historic-schema"));
        assertTrue(data.contains("historic-instruction"));
        assertTrue(data.contains("invalid judge output"));
        verify(logs).preview(runId, caseId, failed.id());
    }

    @Test
    void explicitAttemptOverridesLatestAndCanSwitchBackAgain() {
        var first = evaluation(1, "VALID");
        var second = evaluation(2, "RUNNING");
        arrangeCase(List.of(first, second));
        for (var evaluation : List.of(first, second, first)) {
            assertEquals(evaluation, resolver.selection(context(caseRoute, selection(evaluation.id())), user).evaluation());
        }
    }

    @Test
    void unrelatedAttemptAndCaseNeverReadLogsOrReusePreviousData() {
        arrangeCase(List.of(evaluation(1, "VALID")));
        assertTrue(body(context(caseRoute, selection(UUID.randomUUID()))).contains("unavailable"));
        when(reports.caseDetail(runId, caseId)).thenThrow(new NotFoundException("case not in run"));
        assertTrue(body(context(caseRoute, null)).contains("unavailable"));
        verifyNoInteractions(logs);
    }

    @Test
    void authorizationPrecedesReportEvidenceAndLogReads() {
        when(runs.get(runId)).thenReturn(run());
        doThrow(new NotFoundException("denied")).when(auth).requireProjectView(projectId, user);
        assertTrue(body(context(caseRoute, null)).contains("unavailable"));
        verifyNoInteractions(reports, logs);
        var files = new BenchmarkAssistantArtifacts(resolver, logs).files(context(caseRoute, null), user);
        assertTrue(files.isEmpty());
    }

    @Test
    void roleGatePrecedesAllBenchmarkReads() {
        User member = User.builder().id(UUID.randomUUID()).build();
        assertTrue(resolver.resolve(AssistantScreen.BENCHMARK, context(caseRoute, null), member).getFirst().body().contains("unavailable"));
        verifyNoInteractions(runs, reports, definitions, logs);
    }

    @Test
    void runReportOmitsEnvironmentValuesAndUsesSavedJudge() {
        arrangeCase(List.of());
        String data = body(context("/benchmark/runs/" + runId, null));
        assertTrue(data.contains("BENCHMARK_REPORT"));
        assertTrue(data.contains("CUSTOM_VALUE"));
        assertFalse(data.contains("must-never-reach-assistant"));
        assertTrue(data.contains("historic-schema"));
    }

    @Test
    void definitionRouteReadsDefinitionRatherThanTreatingItsIdAsRun() {
        var config = new BenchmarkRunService.DraftRequest(UUID.randomUUID(), "candidate@1", "MANUAL", "judge", "model", "ru", "",
                List.of(), List.of(), "", Map.of("CUSTOM_VALUE", "secret-value"), Map.of(), "model");
        var basket = new BenchmarkBasketService.Basket(config.basketId(), projectId, "ref@1", List.of("repo"), 1, List.of());
        when(definitions.get(definitionId)).thenReturn(new BenchmarkDefinitionService.View(definitionId, projectId, basket, config,
                1, Instant.EPOCH, Instant.EPOCH, List.of(run()), List.of("CUSTOM_VALUE"), Map.of()));
        String data = body(context("/benchmark/" + definitionId, null));
        assertTrue(data.contains("BENCHMARK_DEFINITION"));
        assertTrue(data.contains("saved_configuration"));
        assertFalse(data.contains("secret-value"));
        assertFalse(data.contains("must-never-reach-assistant"));
        verifyNoInteractions(runs);
    }

    @Test
    void unsavedAdditionalSchemaIsValidatedAndMergedWithoutSaving() {
        var draft = new BenchmarkAssistantContext.Draft("ref@1", "candidate@1", null, "model", "MANUAL",
                List.of("repo"), List.of(), new BenchmarkAssistantContext.Judge("judge", "model", List.of(), List.of(), "Explain maintainability", "{\"properties\":{\"maintainability\":{\"type\":\"integer\"}},\"required\":[\"maintainability\"]}"));
        var live = new BenchmarkAssistantContext(projectId.toString(), null, null, null, "judge", "ru", draft, List.of());
        String data = body(context("/benchmark/new", live));
        assertTrue(data.contains("unsaved_form"));
        assertTrue(data.contains("maintainability"));
        assertTrue(data.contains("\\\"challenger\\\""));
        assertTrue(data.contains("\"valid\":true"));
        verifyNoInteractions(definitions, runs);
    }

    @Test
    void invalidUnsavedSchemaHasExplicitErrorAndKeepsTheDraft() {
        var draft = new BenchmarkAssistantContext.Draft(null, null, null, null, null,
                List.of(), List.of(), new BenchmarkAssistantContext.Judge(null, null, List.of(), List.of(), "", "{unfinished"));
        var live = new BenchmarkAssistantContext(null, null, null, null, "judge", "ru", draft, List.of());
        String data = body(context("/benchmark/new", live));
        assertTrue(data.contains("{unfinished"));
        assertTrue(data.contains("\"valid\":false"));
    }

    @Test
    void anotherProjectsBasketCannotEnterTheDraftContext() {
        UUID basketId = UUID.randomUUID();
        when(baskets.get(basketId)).thenReturn(new BenchmarkBasketService.Basket(basketId, UUID.randomUUID(), "ref", List.of(), 0, List.of()));
        var draft = new BenchmarkAssistantContext.Draft(null, null, basketId.toString(), null, null,
                List.of(), List.of(), new BenchmarkAssistantContext.Judge(null, null, List.of(), List.of(), "", ""));
        var live = new BenchmarkAssistantContext(projectId.toString(), null, null, null, "basket", "ru", draft, List.of());
        assertTrue(body(context("/benchmark/new", live)).contains("unavailable"));
    }
}

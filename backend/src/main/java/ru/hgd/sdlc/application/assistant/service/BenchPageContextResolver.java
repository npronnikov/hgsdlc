package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDefinitionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantRunReader.allowed;
import static ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantRunReader.live;

/** Resolves authoritative page data; UI state supplies selection and unsaved edits only. */
@Component
@RequiredArgsConstructor
public class BenchPageContextResolver implements PageContextResolver {
    private final AuthorizationService authorization;
    private final ObjectMapper json;
    private final BenchmarkDefinitionService definitions;
    private final BenchmarkBasketService baskets;
    private final BenchmarkJudgeDefaults defaults;
    private final BenchmarkAssistantRunReader reader;

    @Override
    public boolean supports(AssistantScreen screen) { return screen == AssistantScreen.BENCHMARK; }

    public BenchmarkAssistantRunReader.Selection selection(ChatContext context, User user) {
        return reader.selection(context, user);
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        if (!allowed(context, user)) return unavailable();
        try {
            return resolveAuthorized(context, user);
        } catch (RuntimeException ex) {
            // An explicit reset prevents a warm agent from answering with the previous selection.
            return unavailable();
        }
    }

    private List<AssistantPageContextService.ContextBlock> unavailable() {
        return List.of(block("BENCHMARK_CONTEXT", "current", Map.of("available", false,
                "reason", "Current benchmark context unavailable; do not reuse earlier page data")));
    }

    private List<AssistantPageContextService.ContextBlock> resolveAuthorized(ChatContext context, User user) {
        List<AssistantPageContextService.ContextBlock> out = new ArrayList<>();
        String route = context.ui().route();
        var live = live(context);
        var selected = selection(context, user);
        if (selected != null) {
            var detail = selected.detail();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("case", detail.data());
            data.put("selectedEvaluation", selected.evaluation());
            data.put("selection", live != null && live.evaluationId() != null ? "explicit" : "latest_attempt");
            data.put("attempts", detail.evaluations().stream().map(e -> Map.of(
                    "id", e.id(), "attempt", e.attempt(), "status", e.status())).toList());
            data.put("tab", live == null ? null : live.tab());
            out.add(block("BENCHMARK_CASE", selected.caseId(), data));
            addJudge(out, selected.runId(), selected.report().judge());
            out.add(block("BENCHMARK_RECOMMENDATION", selected.runId(), reportSummary(selected.report())));
            if (selected.evaluation() != null) out.add(block("BENCHMARK_JUDGE_LOG", selected.evaluation().id(),
                    reader.logPreview(selected)));
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("manifest", detail.evidenceManifest());
            evidence.put("processMetrics", detail.processMetrics());
            evidence.put("tokenUsage", detail.tokenUsage());
            out.add(block("BENCHMARK_EVIDENCE", selected.caseId(), evidence));
            return out;
        }
        if ("/benchmark/new".equals(route)) {
            if (live != null && live.projectId() != null) authorization.requireProjectView(uuid(live.projectId()), user);
            String definitionId = AssistantContextRender.firstEntityId(context, "BENCHMARK");
            if (definitionId != null) addDefinition(out, uuid(definitionId), user);
            if (live != null) {
                if (live.draft() != null && live.draft().basketId() != null) {
                    var basket = baskets.get(uuid(live.draft().basketId()));
                    authorization.requireProjectView(basket.projectId(), user);
                    if (live.projectId() == null || !basket.projectId().equals(uuid(live.projectId()))) {
                        throw new NotFoundException("Basket unavailable in this project");
                    }
                    out.add(block("BENCHMARK_BASKET", basket.id(), Map.of("basket", basket)));
                }
                // Put live data before saved configuration so edits survive the prompt budget.
                out.addFirst(block("BENCHMARK_DRAFT", "unsaved", Map.of("source", "unsaved_form", "form", live)));
                Map<String, Object> validation = new LinkedHashMap<>();
                var judge = live.draft() == null ? null : live.draft().judge();
                try {
                    validation.put("schemaJson", defaults.schema(judge == null ? null : judge.additionalSchemaJson()));
                    validation.put("instruction", defaults.instruction(live.language(), judge == null ? null : judge.additionalInstruction()));
                    validation.put("valid", true);
                } catch (ru.hgd.sdlc.domain.shared.ValidationException ex) {
                    validation.put("valid", false);
                    validation.put("error", ex.getMessage());
                }
                out.add(1, block("BENCHMARK_DRAFT_JUDGE", "unsaved", validation));
            }
            out.add(block("BENCHMARK_JUDGE_DEFAULTS", "current", Map.of("defaults", defaults.get(live == null ? "ru" : live.language()))));
            return out;
        }
        String[] path = route.split("/");
        if (path.length == 4 && "benchmark".equals(path[1]) && "runs".equals(path[2])) {
            UUID id = uuid(path[3]);
            var report = reader.report(id, user);
            var run = report.run();
            out.add(block("BENCHMARK_REPORT", id, reportSummary(report)));
            addJudge(out, id, report.judge());
            out.add(block("BENCHMARK_RUN", id, Map.of("run", safeRun(run))));
            out.add(block("BENCHMARK_EVALUATIONS", id, Map.of("evaluations", report.evaluations())));
        } else if (path.length == 3 && "benchmark".equals(path[1])) {
            addDefinition(out, uuid(path[2]), user);
        } else if ("/benchmark".equals(route)) {
            var projects = authorization.listAccessibleProjects(user).stream().map(p -> p.getId()).toList();
            UUID filter = live == null || live.projectId() == null ? null : uuid(live.projectId());
            if (filter != null) authorization.requireProjectView(filter, user);
            var recent = projects.stream().filter(id -> filter == null || filter.equals(id))
                    .flatMap(id -> definitions.list(id).stream())
                    .sorted(Comparator.comparing(BenchmarkDefinitionService.View::updatedAt).reversed()).toList();
            out.add(block("BENCHMARK_REGISTRY", "registry", Map.of("total", recent.size(), "limit", 20,
                    "benchmarks", recent.stream().limit(20).map(d -> Map.of("id", d.id(), "projectId", d.projectId(),
                            "referenceFlow", d.basket().referenceFlow(), "challengerFlow", d.config().challengerFlow(),
                            "cases", d.basket().cases().size(), "runs", d.runs().size(), "updatedAt", d.updatedAt())).toList())));
        }
        return out;
    }

    private void addDefinition(List<AssistantPageContextService.ContextBlock> out, UUID id, User user) {
        var definition = definitions.get(id);
        authorization.requireProjectView(definition.projectId(), user);
        ObjectNode data = json.valueToTree(definition);
        ((ObjectNode) data.path("config")).remove("env");
        data.set("runs", json.valueToTree(definition.runs().stream().map(this::safeRun).toList()));
        out.add(block("BENCHMARK_DEFINITION", id, Map.of("source", "saved_configuration", "definition", data)));
        out.add(block("BENCHMARK_CONFIG_JUDGE", id, Map.of("schemaJson", defaults.schema(definition.config().additionalSchemaJson()),
                "instruction", defaults.instruction(definition.config().language(), definition.config().additionalInstruction()))));
    }

    private ObjectNode safeRun(BenchmarkRunService.RunView run) {
        ObjectNode data = json.valueToTree(run);
        data.remove("env");
        return data;
    }

    private Map<String, Object> reportSummary(BenchmarkReportService.Report report) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", report.summary());
        data.put("recommendation", report.recommendation());
        data.put("decisions", report.decisions());
        return data;
    }

    private void addJudge(List<AssistantPageContextService.ContextBlock> out, UUID id, BenchmarkReportService.JudgeConfig judge) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source", "run_snapshot");
        data.put("judge", judge);
        out.add(block("BENCHMARK_JUDGE_CONFIG", id, data));
    }

    private AssistantPageContextService.ContextBlock block(String source, Object id, Map<String, Object> data) {
        return new AssistantPageContextService.ContextBlock(source, id.toString(), AssistantContextRender.json(json, data));
    }

    private static UUID uuid(String value) {
        UUID id = AssistantContextRender.parseUuid(value);
        if (id == null) throw new NotFoundException("Invalid benchmark context identifier");
        return id;
    }
}

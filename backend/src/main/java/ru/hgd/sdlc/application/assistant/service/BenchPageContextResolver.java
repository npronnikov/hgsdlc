package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteSummaryView;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

// BENCHMARK v2: реестр сюитов (/benchmark) или деталь сюита (/benchmark/{suiteId}); роли — как @PreAuthorize BenchSuiteController.
@Component
@RequiredArgsConstructor
public class BenchPageContextResolver implements PageContextResolver {

    private static final int SUITES_CAP = 20;
    private static final int CELLS_CAP = 60;

    private final BenchSuiteService benchSuiteService;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.BENCHMARK;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        if (!user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR)) {
            return List.of();
        }
        UUID suiteId = suiteIdFromRoute(context == null || context.ui() == null ? null : context.ui().route());
        return suiteId == null ? registry() : suiteDetail(suiteId);
    }

    // /benchmark/{uuid} → uuid; всё остальное (включая /benchmark и мусорный сегмент) — реестр.
    private static UUID suiteIdFromRoute(String route) {
        if (route == null) {
            return null;
        }
        String[] segs = route.split("/");
        return segs.length == 3 && "benchmark".equals(segs[1]) ? AssistantContextRender.parseUuid(segs[2]) : null;
    }

    private List<AssistantPageContextService.ContextBlock> registry() {
        Map<String, Object> root = new LinkedHashMap<>();
        contract(root);
        List<Map<String, Object>> rows = new ArrayList<>();
        int n = 0;
        for (SuiteSummaryView s : benchSuiteService.listSuites(null, null)) {
            if (s == null || n++ >= SUITES_CAP) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.id() == null ? null : s.id().toString());
            row.put("name", s.name());
            row.put("status", lower(s.status()));
            row.put("variants", s.variantsCount());
            row.put("tasks", s.tasksCount());
            row.put("done", s.doneCount());
            row.put("ok", s.okCount());
            row.put("totalCells", s.totalCells());
            row.put("avgByCand", s.avgByCand());
            row.put("verdict", s.verdict() == null ? null : s.verdict().kind());
            row.put("project", s.projectName());
            row.put("gates", lower(s.gates()));
            row.put("author", s.author());
            rows.add(row);
        }
        root.put("suites", rows);
        return List.of(new AssistantPageContextService.ContextBlock(
                "BENCH_SUITES", "registry", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> suiteDetail(UUID suiteId) {
        SuiteDetailsView view = benchSuiteService.getSuite(suiteId);
        Map<String, Object> root = new LinkedHashMap<>();
        contract(root);
        summaryInto(root, view.summary());
        List<Map<String, Object>> variants = new ArrayList<>();
        if (view.variants() != null) {
            for (var v : view.variants()) {
                Map<String, Object> vm = new LinkedHashMap<>();
                vm.put("ordinal", v.ordinal());
                vm.put("key", v.key());
                vm.put("label", v.label());
                vm.put("flow", v.flowCanonicalName());
                vm.put("version", v.flowVersion());
                vm.put("model", v.model());
                variants.add(vm);
            }
        }
        root.put("variants", variants);
        List<Map<String, Object>> tasks = new ArrayList<>();
        if (view.tasks() != null) {
            for (SuiteDetailsView.SuiteTaskView t : view.tasks()) {
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("id", t.id() == null ? null : t.id().toString());
                tm.put("taskKey", t.taskKey());
                tm.put("title", t.title());
                tm.put("tags", t.tags());
                tasks.add(tm);
            }
        }
        root.put("tasks", tasks);
        List<Map<String, Object>> cells = new ArrayList<>();
        if (view.cells() != null) {
            int n = 0;
            for (SuiteDetailsView.CellView c : view.cells()) {
                if (c == null || n++ >= CELLS_CAP) {
                    continue;
                }
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("variantKey", c.variantKey());
                cm.put("taskId", c.taskId() == null ? null : c.taskId().toString());
                cm.put("attempt", c.attempt());
                cm.put("status", lower(c.status()));
                cm.put("agg", c.agg());
                cm.put("nUnknown", c.nUnknown());
                cm.put("needsHuman", c.needsHuman());
                cm.put("errorCode", c.errorCode());
                cm.put("runId", c.runId() == null ? null : c.runId().toString());
                cm.put("judgeOut", judgeOut(c.judgeOut()));
                if (c.judge() != null) {
                    cm.put("judgeFailed", c.judge().failed());
                }
                cells.add(cm);
            }
        }
        root.put("cells", cells);
        return List.of(new AssistantPageContextService.ContextBlock(
                "BENCH_SUITE", suiteId.toString(), AssistantContextRender.json(objectMapper, root)));
    }

    private void summaryInto(Map<String, Object> root, SuiteSummaryView s) {
        if (s == null) {
            return;
        }
        root.put("id", s.id() == null ? null : s.id().toString());
        root.put("name", s.name());
        root.put("status", lower(s.status()));
        root.put("done", s.doneCount());
        root.put("ok", s.okCount());
        root.put("totalCells", s.totalCells());
        root.put("byCand", s.byCand());
        root.put("avgByCand", s.avgByCand());
        root.put("nReady", s.nReady());
        if (s.verdict() != null) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("kind", s.verdict().kind());
            v.put("wins", s.verdict().wins());
            v.put("ties", s.verdict().ties());
            v.put("margin", s.verdict().margin());
            v.put("delta", s.verdict().delta());
            root.put("verdict", v);
        }
        root.put("project", s.projectName());
        root.put("gates", lower(s.gates()));
        root.put("judgeFlow", s.judgeFlow());
        root.put("author", s.author());
    }

    // key/score/human на запись судьи; reason только при null-score (почему данных нет).
    private static List<Map<String, Object>> judgeOut(List<JudgeOutRecord> records) {
        if (records == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(records.size());
        for (var r : records) {
            if (r == null) {
                continue;
            }
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("key", r.key());
            rm.put("score", r.score());
            if (r.score() == null) {
                rm.put("reason", r.reason());
            }
            if (Boolean.TRUE.equals(r.human())) {
                rm.put("human", true);
            }
            out.add(rm);
        }
        return out;
    }

    // статусы/гейты на проводе REST — lowercase; держим контекст в том же виде
    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static void contract(Map<String, Object> root) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("suiteStatuses", List.of("running", "evaluating", "completed", "failed", "cancelled"));
        c.put("cellStatuses", List.of("pending", "running", "evaluating", "done", "failed", "skipped"));
        c.put("gatesModes", List.of("auto_approve", "manual"));
        c.put("actions", List.of("create suite", "cancel suite", "rerun cell", "rerun cell judge",
                "override score", "export suite"));
        root.put("bench", c);
    }
}

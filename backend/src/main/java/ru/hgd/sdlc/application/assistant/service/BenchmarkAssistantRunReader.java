package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.BenchmarkAssistantContext;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Shared, authorized reads for report context and the selected attempt's log snapshots. */
@Service
@RequiredArgsConstructor
public class BenchmarkAssistantRunReader {
    private final BenchmarkRunService runs;
    private final BenchmarkReportService reports;
    private final AuthorizationService authorization;
    private final BenchmarkAssistantLogs logs;

    public static BenchmarkAssistantContext live(ChatContext context) {
        return context.changes().stream().filter(Objects::nonNull).map(c -> c.benchmark())
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    public record Selection(UUID runId, UUID caseId, BenchmarkReportService.Report report,
                            BenchmarkReportService.CaseDetail detail, BenchmarkReportService.Evaluation evaluation) {}

    /** Shared authorization for inline data and file snapshots. Never accepts a path from the client. */
    public Selection selection(ChatContext context, User user) {
        if (!allowed(context, user)) return null;
        String[] path = context.ui().route().split("/");
        if (path.length != 6 || !"benchmark".equals(path[1]) || !"runs".equals(path[2])
                || !"cases".equals(path[4])) return null;
        UUID runId = uuid(path[3]);
        UUID caseId = uuid(path[5]);
        var run = runs.get(runId);
        authorization.requireProjectView(run.projectId(), user);
        var report = reports.get(runId);
        var detail = reports.caseDetail(runId, caseId); // also validates case membership
        var live = live(context);
        var evaluation = live != null && live.evaluationId() != null
                ? detail.evaluations().stream().filter(e -> e.id().equals(uuid(live.evaluationId())))
                    .findFirst().orElseThrow(() -> new NotFoundException("Judge attempt unavailable in this case"))
                : detail.evaluations().stream().max(Comparator.comparingInt(BenchmarkReportService.Evaluation::attempt)).orElse(null);
        return new Selection(runId, caseId, report, detail, evaluation);
    }

    public static boolean allowed(ChatContext context, User user) {
        return user != null && user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR) && context != null
                && context.ui() != null && context.ui().screen() == AssistantScreen.BENCHMARK && context.ui().route() != null;
    }

    public BenchmarkReportService.Report report(UUID runId, User user) {
        var run = runs.get(runId);
        authorization.requireProjectView(run.projectId(), user);
        return reports.get(runId);
    }

    public Map<String, Object> logPreview(Selection selection) {
        return logs.preview(selection.runId(), selection.caseId(), selection.evaluation().id());
    }

    private static UUID uuid(String raw) {
        UUID id = AssistantContextRender.parseUuid(raw);
        if (id == null) throw new NotFoundException("Invalid benchmark context identifier");
        return id;
    }
}

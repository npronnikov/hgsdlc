package ru.hgd.sdlc.adapters.rest.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogChunk;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
@RequiredArgsConstructor
public class BenchmarkReportController {
    private final BenchmarkReportService reports;
    private final BenchmarkRunService runs;
    private final BenchmarkJudgeService judges;
    private final BenchmarkJudgeLogService judgeLogs;
    private final AuthorizationService authorization;

    public record DecisionRequest(String decision, String comment) {}

    @GetMapping("/runs/{id}/report")
    public BenchmarkReportService.Report report(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return reports.get(id);
    }

    @GetMapping("/runs/{id}/cases/{caseId}")
    public BenchmarkReportService.CaseDetail caseDetail(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return reports.caseDetail(id, caseId);
    }

    @GetMapping("/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log")
    public BenchmarkJudgeLogChunk judgeLog(@PathVariable UUID id, @PathVariable UUID caseId,
            @PathVariable UUID evaluationId, @RequestParam(defaultValue = "stdout") String source,
            @RequestParam(defaultValue = "0") long offset, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String callerCredential) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return judgeLogs.read(id, caseId, evaluationId, source, offset, callerCredential);
    }

    @PostMapping("/runs/{id}/cases/{caseId}/judge/retry")
    public BenchmarkReportService.Report retry(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = report(id, user).run();
        if (run.cases().stream().noneMatch(item -> caseId.equals(item.id()))) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
        judges.retry(caseId);
        return reports.get(id);
    }

    @PostMapping("/runs/{id}/recommendations/{recommendationId}/decisions")
    public BenchmarkReportService.Decision decide(@PathVariable UUID id, @PathVariable UUID recommendationId,
            @RequestBody DecisionRequest request, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        if (!id.equals(reports.runIdForRecommendation(recommendationId))) {
            throw new NotFoundException("Recommendation not found in this Benchmark Run");
        }
        return reports.decide(recommendationId,
                request.decision() == null ? "" : request.decision().toUpperCase(),
                request.comment(), user.getUsername());
    }
}

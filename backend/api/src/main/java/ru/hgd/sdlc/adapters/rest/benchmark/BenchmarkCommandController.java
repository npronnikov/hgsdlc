package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeRetry;
import ru.hgd.sdlc.application.benchmark.BenchmarkRecommendationDecision;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkCaseStop;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkCommandController {
    private final BenchmarkRunQueries runs;
    private final BenchmarkReportQueries reports;
    private final OwnedBenchmarkCaseStop cancellation;
    private final BenchmarkJudgeRetry retry;
    private final BenchmarkRecommendationDecision decisions;
    private final AuthorizationService authorization;

    public BenchmarkCommandController(BenchmarkRunQueries runs, BenchmarkReportQueries reports,
            OwnedBenchmarkCaseStop cancellation, BenchmarkJudgeRetry retry, BenchmarkRecommendationDecision decisions,
            AuthorizationService authorization) {
        this.runs = runs;
        this.reports = reports;
        this.cancellation = cancellation;
        this.retry = retry;
        this.decisions = decisions;
        this.authorization = authorization;
    }

    @PostMapping("/runs/{id}/cases/{caseId}/cancel")
    public BenchmarkRunQueries.RunView cancel(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        requireCase(run, caseId);
        cancellation.cancel(caseId, user);
        return runs.get(id);
    }

    @PostMapping("/runs/{id}/cases/{caseId}/judge/retry")
    public BenchmarkReportQueries.Report retry(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        requireCase(reports.get(id).run(), caseId);
        retry.retry(caseId);
        return reports.get(id);
    }

    public record DecisionRequest(String decision, String comment) {}

    @PostMapping("/runs/{id}/recommendations/{recommendationId}/decisions")
    public BenchmarkReportQueries.Decision decide(@PathVariable UUID id, @PathVariable UUID recommendationId,
            @RequestBody DecisionRequest request, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        if (!id.equals(decisions.runIdForRecommendation(recommendationId))) {
            throw new NotFoundException("Recommendation not found in this Benchmark Run");
        }
        return decisions.decide(recommendationId,
                request.decision() == null ? "" : request.decision().toUpperCase(),
                request.comment(), user.getUsername());
    }

    private static void requireCase(BenchmarkRunQueries.RunView run, UUID caseId) {
        if (run.cases().stream().noneMatch(item -> caseId.equals(item.id()))) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
    }
}

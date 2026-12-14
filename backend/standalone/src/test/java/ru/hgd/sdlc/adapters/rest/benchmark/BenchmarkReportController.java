package ru.hgd.sdlc.adapters.rest.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeService;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;

@RestController
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
@RequiredArgsConstructor
public class BenchmarkReportController {
    private final BenchmarkReportService reports;
    private final BenchmarkRunService runs;
    private final BenchmarkJudgeService judges;
    private final AuthorizationService authorization;

    public record DecisionRequest(String decision, String comment) {}

    @PostMapping("/runs/{id}/cases/{caseId}/judge/retry")
    public BenchmarkReportService.Report retry(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        if (reports.get(id).run().cases().stream().noneMatch(item -> caseId.equals(item.id()))) {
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

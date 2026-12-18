package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkReportReadController {
    private final BenchmarkReportQueries reports;
    private final BenchmarkRunQueries runs;
    private final BenchmarkJudgeDefaults judgeDefaults;
    private final AuthorizationService authorization;

    public BenchmarkReportReadController(BenchmarkReportQueries reports, BenchmarkRunQueries runs,
            BenchmarkJudgeDefaults judgeDefaults, AuthorizationService authorization) {
        this.reports = reports;
        this.runs = runs;
        this.judgeDefaults = judgeDefaults;
        this.authorization = authorization;
    }

    @GetMapping("/judge-defaults")
    public BenchmarkJudgeDefaults.Defaults judgeDefaults(@RequestParam(defaultValue = "ru") String language) {
        return judgeDefaults.get(language);
    }

    @GetMapping("/runs/{id}/report")
    public BenchmarkReportQueries.Report report(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return reports.get(id);
    }

    @GetMapping("/runs/{id}/cases/{caseId}")
    public BenchmarkReportQueries.CaseDetail caseDetail(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return reports.caseDetail(id, caseId);
    }
}

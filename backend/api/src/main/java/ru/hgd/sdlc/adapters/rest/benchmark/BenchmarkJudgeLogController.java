package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogChunk;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkJudgeLogController {
    private final BenchmarkJudgeLogLookup lookup;
    private final BenchmarkJudgeLogService judgeLogs;

    public BenchmarkJudgeLogController(BenchmarkJudgeLogLookup lookup, BenchmarkJudgeLogService judgeLogs) {
        this.lookup = lookup;
        this.judgeLogs = judgeLogs;
    }

    @GetMapping("/runs/{id}/cases/{caseId}/evaluations/{evaluationId}/log")
    public BenchmarkJudgeLogChunk judgeLog(@PathVariable UUID id, @PathVariable UUID caseId,
            @PathVariable UUID evaluationId, @RequestParam(defaultValue = "stdout") String source,
            @RequestParam(defaultValue = "0") long offset, @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String callerCredential) {
        lookup.requireBenchmarkView(id, user);
        return judgeLogs.read(id, caseId, evaluationId, source, offset, callerCredential);
    }
}

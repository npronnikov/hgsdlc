package ru.hgd.sdlc.adapters.rest.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark/v3")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
@RequiredArgsConstructor
public class BenchmarkRunController {
    private final BenchmarkRunService runs;
    private final BenchmarkBasketService baskets;
    private final BenchmarkDispatcher dispatcher;
    private final BenchmarkJudgeDefaults judgeDefaults;
    private final AuthorizationService authorization;

    public record StartRequest(long resourceVersion) {}
    public record UpdateRequest(long resourceVersion, BenchmarkRunService.DraftRequest draft) {}

    @GetMapping("/judge-defaults")
    public BenchmarkJudgeDefaults.Defaults judgeDefaults(@RequestParam(defaultValue = "ru") String language) {
        return judgeDefaults.get(language);
    }

    @GetMapping("/runs")
    public List<BenchmarkRunService.RunView> list(@RequestParam UUID projectId,
            @AuthenticationPrincipal User user) {
        authorization.requireProjectView(projectId, user);
        return runs.list(projectId);
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkRunService.RunView draft(@RequestBody BenchmarkRunService.DraftRequest request,
            @AuthenticationPrincipal User user) {
        var basket = baskets.get(request.basketId());
        authorization.requireProjectView(basket.projectId(), user);
        return runs.get(runs.createDraft(request, user.getUsername()));
    }

    @GetMapping("/runs/{id}")
    public BenchmarkRunService.RunView get(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return run;
    }

    @PutMapping("/runs/{id}")
    public BenchmarkRunService.RunView update(@PathVariable UUID id, @RequestBody UpdateRequest request,
            @AuthenticationPrincipal User user) {
        get(id, user);
        return runs.updateDraft(id, request.draft(), request.resourceVersion());
    }

    @PostMapping("/runs/{id}/start")
    public BenchmarkRunService.RunView start(@PathVariable UUID id, @RequestBody StartRequest request,
            @AuthenticationPrincipal User user) {
        get(id, user);
        return runs.start(id, request.resourceVersion());
    }

    @PostMapping("/runs/{id}/cases/{caseId}/cancel")
    public BenchmarkRunService.RunView cancelCase(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        var run = get(id, user);
        if (run.cases().stream().noneMatch(item -> caseId.equals(item.id()))) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
        dispatcher.cancelCase(caseId, user);
        return runs.get(id);
    }
}

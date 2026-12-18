package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkRunReadController {
    private final BenchmarkRunQueries runs;
    private final AuthorizationService authorization;

    public BenchmarkRunReadController(BenchmarkRunQueries runs, AuthorizationService authorization) {
        this.runs = runs;
        this.authorization = authorization;
    }

    @GetMapping("/runs")
    public List<BenchmarkRunQueries.RunView> list(@RequestParam UUID projectId,
            @AuthenticationPrincipal User user) {
        authorization.requireProjectView(projectId, user);
        return runs.list(projectId);
    }

    @GetMapping("/runs/{id}")
    public BenchmarkRunQueries.RunView get(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var run = runs.get(id);
        authorization.requireProjectView(run.projectId(), user);
        return run;
    }
}

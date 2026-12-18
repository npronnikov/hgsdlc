package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDeletionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkRunDeletionController {
    private final BenchmarkRunQueries runs;
    private final BenchmarkDeletionService deletion;
    private final AuthorizationService authorization;

    public BenchmarkRunDeletionController(BenchmarkRunQueries runs, BenchmarkDeletionService deletion,
            AuthorizationService authorization) {
        this.runs = runs;
        this.deletion = deletion;
        this.authorization = authorization;
    }

    @DeleteMapping("/runs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        authorization.requireProjectView(runs.get(id).projectId(), user);
        deletion.deleteRun(id);
    }
}

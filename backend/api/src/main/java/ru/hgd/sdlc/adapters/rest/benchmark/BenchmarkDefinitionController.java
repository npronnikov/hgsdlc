package ru.hgd.sdlc.adapters.rest.benchmark;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDeletionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDefinitionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark/benchmarks")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkDefinitionController {
    private final BenchmarkDefinitionService definitions;
    private final BenchmarkDeletionService deletion;
    private final BenchmarkBasketService baskets;
    private final AuthorizationService authorization;
    private final HttpServletRequest servletRequest;

    public BenchmarkDefinitionController(BenchmarkDefinitionService definitions, BenchmarkDeletionService deletion,
            BenchmarkBasketService baskets, AuthorizationService authorization, HttpServletRequest servletRequest) {
        this.definitions = definitions;
        this.deletion = deletion;
        this.baskets = baskets;
        this.authorization = authorization;
        this.servletRequest = servletRequest;
    }

    public record UpdateRequest(long resourceVersion, BenchmarkRunService.DraftRequest config) {}
    public record LaunchRequest(long resourceVersion, long basketVersion) {}

    public record RegistryProject(UUID id, String name) {}

    public record RegistryResponse(List<RegistryProject> projects, List<BenchmarkDefinitionService.RegistryRow> benchmarks) {}

    @GetMapping
    public List<BenchmarkDefinitionService.View> list(@RequestParam UUID projectId,
                                                       @AuthenticationPrincipal User user) {
        authorization.requireProjectView(projectId, user);
        return definitions.list(projectId);
    }

    @GetMapping("/registry")
    public RegistryResponse registry(@AuthenticationPrincipal User user) {
        List<RegistryProject> projects = authorization.listAccessibleProjects(user).stream()
                .map(project -> new RegistryProject(project.getId(), project.getName())).toList();
        return new RegistryResponse(projects, definitions.registry(projects.stream().map(RegistryProject::id).toList()));
    }

    @PostMapping
    @Idempotent(scope = "benchmark-definition-create")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkDefinitionService.View create(@RequestBody BenchmarkRunService.DraftRequest config,
                                                   @AuthenticationPrincipal User user) {
        if (config == null || config.basketId() == null) throw new ValidationException("basket_id is required");
        var basket = baskets.get(config.basketId());
        authorization.requireProjectView(basket.projectId(), user);
        return definitions.create(config, user.getUsername());
    }

    @GetMapping("/{id}")
    public BenchmarkDefinitionService.View get(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var definition = definitions.get(id);
        authorization.requireProjectView(definition.projectId(), user);
        return definition;
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        get(id, user);
        deletion.deleteBenchmark(id);
    }

    @PutMapping("/{id}")
    public BenchmarkDefinitionService.View update(@PathVariable UUID id, @RequestBody UpdateRequest request,
                                                   @AuthenticationPrincipal User user) {
        get(id, user);
        return definitions.update(id, request.config(), request.resourceVersion());
    }

    @PostMapping("/{id}/runs")
    @Idempotent(scope = "benchmark-run-launch")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkRunService.RunView launch(@PathVariable UUID id, @RequestBody LaunchRequest request,
            @AuthenticationPrincipal User user) {
        get(id, user);
        // Keep the transport credential out of the idempotency request hash.
        return definitions.launch(id, request.resourceVersion(), request.basketVersion(), user,
                servletRequest.getHeader(HttpHeaders.AUTHORIZATION));
    }
}

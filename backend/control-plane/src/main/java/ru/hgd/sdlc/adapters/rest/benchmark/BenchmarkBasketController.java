package ru.hgd.sdlc.adapters.rest.benchmark;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyAspect;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class BenchmarkBasketController {
    private final BenchmarkBasketService baskets;
    private final AuthorizationService authorization;

    public BenchmarkBasketController(BenchmarkBasketService baskets, AuthorizationService authorization) {
        this.baskets = baskets;
        this.authorization = authorization;
    }

    public record CreateBasket(UUID projectId, String referenceFlow, List<String> repositoryAliases) {}
    public record AddCase(UUID sourceRunId) {}

    @GetMapping("/projects/{projectId}/sources")
    public List<BenchmarkBasketService.SourceOption> sources(@PathVariable UUID projectId,
            @RequestParam String referenceFlow, @RequestParam List<String> repositoryAliases,
            @AuthenticationPrincipal User user) {
        authorization.requireProjectView(projectId, user);
        return baskets.eligibleSources(projectId, referenceFlow, repositoryAliases);
    }

    @PostMapping("/baskets")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkBasketService.Basket create(@RequestBody CreateBasket request,
            @AuthenticationPrincipal User user) {
        authorization.requireProjectView(request.projectId(), user);
        return baskets.get(baskets.create(request.projectId(), request.referenceFlow(),
                request.repositoryAliases(), user.getUsername()));
    }

    @GetMapping("/baskets/{id}")
    public BenchmarkBasketService.Basket get(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        var basket = baskets.get(id);
        authorization.requireProjectView(basket.projectId(), user);
        return basket;
    }

    @PostMapping("/baskets/{id}/copy")
    @Idempotent(scope = "benchmark-basket-copy")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkBasketService.Basket copy(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        return baskets.copy(id, user, IdempotencyAspect.delegatedRequest(BenchmarkBasketService.Basket.class));
    }

    @PostMapping("/baskets/{id}/cases")
    @ResponseStatus(HttpStatus.CREATED)
    public BenchmarkBasketService.Basket addCase(@PathVariable UUID id, @RequestBody AddCase request,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String callerCredential) {
        var basket = get(id, user);
        return baskets.addCase(basket.id(), request.sourceRunId(), user, callerCredential);
    }

    @DeleteMapping("/baskets/{id}/cases/{caseId}")
    public BenchmarkBasketService.Basket removeCase(@PathVariable UUID id, @PathVariable UUID caseId,
            @AuthenticationPrincipal User user) {
        get(id, user);
        return baskets.removeCase(id, caseId);
    }

    @GetMapping("/baskets/{id}/cases/{sourceRunId}/health")
    public BenchmarkSourceHealth health(@PathVariable UUID id, @PathVariable UUID sourceRunId,
            @AuthenticationPrincipal User user,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String callerCredential) {
        var basket = get(id, user);
        if (basket.cases().stream().noneMatch(item -> item.sourceRunId().equals(sourceRunId))) {
            throw new NotFoundException("Source Run is not in this basket");
        }
        return baskets.health(sourceRunId, basket.aliases(), callerCredential);
    }
}

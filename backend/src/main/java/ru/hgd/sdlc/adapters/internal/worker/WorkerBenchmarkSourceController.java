package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService.Health;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerBenchmarkSourceController.WorkerSchemaV2.class)
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class WorkerBenchmarkSourceController {
    private final WorkerRunAccess access;
    private final BenchmarkBasketService baskets;

    public WorkerBenchmarkSourceController(WorkerRunAccess access, BenchmarkBasketService baskets) {
        this.access = access;
        this.baskets = baskets;
    }

    @PostMapping(WorkerBenchmarkSourceRequest.PATH)
    public ResponseEntity<Health> inspect(@PathVariable UUID runId, @RequestBody WorkerBenchmarkSourceRequest request,
            @AuthenticationPrincipal User actor) {
        var identity = request.requireIdentity();
        long sourceVersion = request.requireSourceVersion();
        var aliases = request.requireAliases();
        try {
            if (access.findOwnedRun(runId, identity.workerId(), identity.incarnationId(), actor).isEmpty()) {
                return staleOwner();
            }
            return ResponseEntity.ok(baskets.inspectOwnedSource(runId, identity, sourceVersion, aliases, actor));
        } catch (RunWorkerUnavailableException stale) {
            return staleOwner();
        }
    }

    private static ResponseEntity<Health> staleOwner() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE)
                .build();
    }

    static class WorkerSchemaV2 implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return "true".equalsIgnoreCase(context.getEnvironment().getProperty("hgsdlc.worker.schema-v2.enabled"));
        }
    }
}

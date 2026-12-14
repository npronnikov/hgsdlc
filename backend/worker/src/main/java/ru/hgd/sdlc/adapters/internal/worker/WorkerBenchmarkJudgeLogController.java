package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogChunk;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerExecutionMode.V2Schema.class)
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class WorkerBenchmarkJudgeLogController {
    private final BenchmarkJudgeLogFiles logs;
    private final BenchmarkJudgeLogLookup lookup;

    public WorkerBenchmarkJudgeLogController(BenchmarkJudgeLogFiles logs, BenchmarkJudgeLogLookup lookup) {
        this.logs = logs;
        this.lookup = lookup;
    }

    @PostMapping(WorkerBenchmarkJudgeLogRequest.PATH)
    public ResponseEntity<BenchmarkJudgeLogChunk> read(@PathVariable UUID runId, @PathVariable UUID caseId,
            @PathVariable UUID evaluationId, @RequestBody WorkerBenchmarkJudgeLogRequest request,
            @AuthenticationPrincipal User actor) {
        var identity = request.requireIdentity();
        if (request.offset() == null) {
            throw new ValidationException("Judge log offset is required");
        }
        try {
            var location = lookup.locateAuthorized(runId, caseId, evaluationId, request.source(), request.offset(), actor);
            return ResponseEntity.ok(logs.readOwned(runId, location, identity, request.source(), request.offset()));
        } catch (RunWorkerUnavailableException stale) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
    }
}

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
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService.LogChunk;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerExecutionMode.V2Schema.class)
@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
public class WorkerBenchmarkJudgeLogController {
    static final String PATH = "/internal/worker/benchmarks/{runId}/cases/{caseId}/evaluations/{evaluationId}/log";
    private final BenchmarkJudgeLogService logs;

    public WorkerBenchmarkJudgeLogController(BenchmarkJudgeLogService logs) {
        this.logs = logs;
    }

    record Request(String workerId, UUID incarnationId, String source, Long offset) {
        Identity requireIdentity() {
            if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
                throw new ValidationException("A valid worker identity is required");
            }
            return new Identity(workerId, incarnationId);
        }
    }

    @PostMapping(PATH)
    public ResponseEntity<LogChunk> read(@PathVariable UUID runId, @PathVariable UUID caseId,
            @PathVariable UUID evaluationId, @RequestBody Request request, @AuthenticationPrincipal User actor) {
        var identity = request.requireIdentity();
        if (request.offset() == null) {
            throw new ValidationException("Judge log offset is required");
        }
        try {
            return ResponseEntity.ok(logs.readOwned(runId, caseId, evaluationId, request.source(), request.offset(),
                    identity, actor));
        } catch (RunWorkerUnavailableException stale) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
        }
    }
}

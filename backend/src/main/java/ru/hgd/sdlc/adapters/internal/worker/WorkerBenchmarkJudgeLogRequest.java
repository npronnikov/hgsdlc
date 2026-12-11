package ru.hgd.sdlc.adapters.internal.worker;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

public record WorkerBenchmarkJudgeLogRequest(String workerId, UUID incarnationId, String source, Long offset) {
    public static final String PATH =
            "/internal/worker/benchmarks/{runId}/cases/{caseId}/evaluations/{evaluationId}/log";

    public Identity requireIdentity() {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
            throw new ValidationException("A valid worker identity is required");
        }
        return new Identity(workerId, incarnationId);
    }
}

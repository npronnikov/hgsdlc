package ru.hgd.sdlc.application.externalgate.service;

import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.result.ExternalGateViews.ExecutionView;
import ru.hgd.sdlc.application.externalgate.result.ExternalGateViews.ExchangeView;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Execution owner's projections for external-gate detail and exchange history. */
public class ExternalGateRunViews {
    private final ExternalGateExecutionRepository executions;
    private final ExternalGateExchangeRepository exchanges;
    private final ExternalGateDispatchRetry retry;

    public ExternalGateRunViews(ExternalGateExecutionRepository executions, ExternalGateExchangeRepository exchanges,
            ExternalGateDispatchRetry retry) {
        this.executions = executions;
        this.exchanges = exchanges;
        this.retry = retry;
    }

    public Optional<ExecutionView> findById(UUID executionId) {
        return executions.findById(executionId).map(ExternalGateRunViews::execution);
    }

    public List<ExecutionView> findByRunId(UUID runId) {
        return executions.findByRunId(runId).stream().map(ExternalGateRunViews::execution).toList();
    }

    public Optional<ExecutionView> findByNodeExecutionId(UUID nodeExecutionId) {
        return executions.findByNodeExecutionId(nodeExecutionId).map(ExternalGateRunViews::execution);
    }

    public List<ExchangeView> findExchanges(UUID executionId) {
        return exchanges.findByExecutionIdOrderBySequenceNo(executionId).stream()
                .map(ExternalGateRunViews::exchange).toList();
    }

    public ExecutionView retryDispatch(UUID executionId, String actor) {
        return execution(retry.retryDispatch(executionId, actor));
    }

    private static ExecutionView execution(ExternalGateExecutionEntity source) {
        return new ExecutionView(source.getId(), source.getRunId(), source.getNodeId(), source.getAdapterId(),
                source.getProviderType(), source.getCompletionMode() == null ? null : source.getCompletionMode().name(),
                source.getStatus() == null ? null : source.getStatus().name(),
                source.getDeadlineAt(), source.getExternalPhase(), source.getExternalLocator(), source.getPollCount(),
                source.getRoute(), source.getErrorCode(), source.getStartedAt(), source.getFinishedAt(),
                source.getStepSummaryJson());
    }

    private static ExchangeView exchange(ExternalGateExchangeEntity source) {
        return new ExchangeView(source.getId(), source.getSequenceNo(), source.getDirection() == null ? null : source.getDirection().name(),
                source.getExchangeType(), source.getDuplicateCount(), source.getRequestMethod(), source.getRequestUrl(),
                source.getRequestHeadersJson(), source.getRequestBody(), source.getResponseCode(),
                source.getResponseBody(), source.getObservation(), source.getErrorCode(), source.getDurationMs(),
                source.getCreatedAt());
    }
}

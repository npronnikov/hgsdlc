package ru.hgd.sdlc.adapters.rest.externalgate;

import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunViews;
import ru.hgd.sdlc.application.externalgate.result.ExternalGateViews.ExecutionView;
import ru.hgd.sdlc.application.externalgate.result.ExternalGateViews.ExchangeView;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterRuntimeQueries;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only данные внешнего гейта для страницы рана (статусы попыток, журнал
 * exchange) + ручной retry. Доступ — тот же run-scope, что у остальных рантайм
 * эндпоинтов: просмотр через requireRunView, retry через requireRunOperate.
 */
@RestController
public class ExternalGateRunController {

    private final ExternalGateRunViews runViews;
    private final ExternalAdapterRuntimeQueries adapterConfigs;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;

    public ExternalGateRunController(ExternalGateRunViews runViews,
            ExternalAdapterRuntimeQueries adapterConfigs, AuthorizationService authorizationService,
            ObjectMapper objectMapper) {
        this.runViews = runViews;
        this.adapterConfigs = adapterConfigs;
        this.authorizationService = authorizationService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/api/runs/{runId}/external-gates")
    public List<Map<String, Object>> runGates(
            @PathVariable UUID runId,
            @RequestParam(value = "nodeExecutionId", required = false) UUID nodeExecutionId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireRunViewSnapshot(runId, user);
        if (nodeExecutionId != null) {
            return runViews.findByNodeExecutionId(nodeExecutionId)
                    .filter(execution -> runId.equals(execution.runId()))
                    .map(execution -> List.of(toView(execution)))
                    .orElseGet(List::of);
        }
        return runViews.findByRunId(runId).stream()
                .map(this::toView)
                .toList();
    }

    @GetMapping("/api/external-gates/executions/{executionId}/exchanges")
    public List<Map<String, Object>> exchanges(
            @PathVariable UUID executionId,
            @AuthenticationPrincipal User user
    ) {
        ExecutionView execution = requireExecutionForView(executionId, user);
        return runViews.findExchanges(execution.id()).stream()
                .map(ExternalGateRunController::toExchangeView)
                .toList();
    }

    /** Ручной повтор триггера после DELIVERY_UNKNOWN (оператор проверил внешнюю систему). */
    @PostMapping("/api/external-gates/executions/{executionId}/retry-dispatch")
    public Map<String, Object> retryDispatch(
            @PathVariable UUID executionId,
            @AuthenticationPrincipal User user
    ) {
        ExecutionView execution = runViews.findById(executionId)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException(
                        "External gate execution not found: " + executionId));
        authorizationService.requireRunOperateSnapshot(execution.runId(), user);
        var retried = runViews.retryDispatch(executionId, user == null ? null : user.getUsername());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", retried.id().toString());
        view.put("status", retried.status().toLowerCase());
        return view;
    }

    private ExecutionView requireExecutionForView(UUID executionId, User user) {
        ExecutionView execution = runViews.findById(executionId)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException(
                        "External gate execution not found: " + executionId));
        authorizationService.requireRunViewSnapshot(execution.runId(), user);
        return execution;
    }

    private Map<String, Object> toView(ExecutionView execution) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", execution.id().toString());
        view.put("node_id", execution.nodeId());
        view.put("adapter_id", execution.adapterId());
        view.put("adapter_display_name", adapterConfigs.findById(execution.adapterId())
                .map(ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity::getDisplayName)
                .orElse(execution.adapterId()));
        view.put("provider_type", execution.providerType());
        view.put("completion_mode", execution.completionMode().toLowerCase());
        view.put("status", execution.status().toLowerCase());
        view.put("deadline_at", execution.deadlineAt().toString());
        view.put("external_phase", execution.externalPhase());
        view.put("external_locator", execution.externalLocator());
        view.put("poll_count", execution.pollCount());
        view.put("route", execution.route());
        view.put("error_code", execution.errorCode());
        view.put("started_at", execution.startedAt().toString());
        view.put("finished_at", execution.finishedAt() == null ? null : execution.finishedAt().toString());
        // Сводка ответа адаптера (reason/evidence) для панели узла
        view.put("step_summary", parseJson(execution.stepSummaryJson()));
        return view;
    }

    private Object parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    private static Map<String, Object> toExchangeView(ExchangeView exchange) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", exchange.id().toString());
        view.put("sequence_no", exchange.sequenceNo());
        view.put("direction", exchange.direction());
        view.put("exchange_type", exchange.exchangeType());
        view.put("duplicate_count", exchange.duplicateCount());
        view.put("request_method", exchange.requestMethod());
        view.put("request_url", exchange.requestUrl());
        view.put("request_headers_json", exchange.requestHeadersJson());
        view.put("request_body", exchange.requestBody());
        view.put("response_code", exchange.responseCode());
        view.put("response_body", exchange.responseBody());
        view.put("observation", exchange.observation());
        view.put("error_code", exchange.errorCode());
        view.put("duration_ms", exchange.durationMs());
        view.put("created_at", exchange.createdAt().toString());
        return view;
    }
}

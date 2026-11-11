package ru.hgd.sdlc.adapters.rest.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePreflightService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;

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
@RequiredArgsConstructor
public class ExternalGateRunController {

    private final ExternalGateExecutionRepository executionRepository;
    private final ExternalGateExchangeRepository exchangeRepository;
    private final ExternalGateTxService txService;
    private final ExternalGatePreflightService preflightService;
    private final ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository adapterConfigs;
    private final AuthorizationService authorizationService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    /** Preflight late binding-а: ok / choice_required / missing по каждому узлу флоу. */
    @GetMapping("/api/runs/external-gate-preflight")
    public List<Map<String, Object>> preflight(
            @org.springframework.web.bind.annotation.RequestParam("flow_canonical_name") String flowCanonicalName,
            @org.springframework.web.bind.annotation.RequestParam("project_id") UUID projectId,
            @RequestParam(value = "debug_mode", defaultValue = "false") boolean debugMode,
            @AuthenticationPrincipal User user
    ) {
        return preflightService.preflight(flowCanonicalName, projectId, debugMode, user).stream()
                .map(node -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("node_id", node.nodeId());
                    view.put("adapter_type", node.adapterType());
                    view.put("status", node.status());
                    view.put("active_adapters", node.activeAdapters().stream()
                            .map(adapter -> Map.of("id", adapter.id(), "display_name", adapter.displayName(),
                                    "referenced_env_keys", adapter.referencedEnvKeys(),
                                    "parameter_locations", adapter.parameterLocations()))
                            .toList());
                    return view;
                })
                .toList();
    }

    @GetMapping("/api/runs/{runId}/external-gates")
    public List<Map<String, Object>> runGates(
            @PathVariable UUID runId,
            @RequestParam(value = "nodeExecutionId", required = false) UUID nodeExecutionId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireRunView(runId, user);
        if (nodeExecutionId != null) {
            return executionRepository.findByNodeExecutionId(nodeExecutionId)
                    .filter(execution -> runId.equals(execution.getRunId()))
                    .map(execution -> List.of(toView(execution)))
                    .orElseGet(List::of);
        }
        return executionRepository.findByRunId(runId).stream()
                .map(this::toView)
                .toList();
    }

    @GetMapping("/api/external-gates/executions/{executionId}/exchanges")
    public List<Map<String, Object>> exchanges(
            @PathVariable UUID executionId,
            @AuthenticationPrincipal User user
    ) {
        ExternalGateExecutionEntity execution = requireExecutionForView(executionId, user);
        return exchangeRepository.findByExecutionIdOrderBySequenceNo(execution.getId()).stream()
                .map(ExternalGateRunController::toExchangeView)
                .toList();
    }

    /** Ручной повтор триггера после DELIVERY_UNKNOWN (оператор проверил внешнюю систему). */
    @PostMapping("/api/external-gates/executions/{executionId}/retry-dispatch")
    public Map<String, Object> retryDispatch(
            @PathVariable UUID executionId,
            @AuthenticationPrincipal User user
    ) {
        ExternalGateExecutionEntity execution = executionRepository.findById(executionId)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException(
                        "External gate execution not found: " + executionId));
        authorizationService.requireRunOperate(execution.getRunId(), user);
        var retried = txService.retryDispatch(executionId, user == null ? null : user.getUsername());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", retried.getId().toString());
        view.put("status", retried.getStatus().name().toLowerCase());
        return view;
    }

    private ExternalGateExecutionEntity requireExecutionForView(UUID executionId, User user) {
        ExternalGateExecutionEntity execution = executionRepository.findById(executionId)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException(
                        "External gate execution not found: " + executionId));
        authorizationService.requireRunView(execution.getRunId(), user);
        return execution;
    }

    private Map<String, Object> toView(ExternalGateExecutionEntity execution) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", execution.getId().toString());
        view.put("node_id", execution.getNodeId());
        view.put("adapter_id", execution.getAdapterId());
        view.put("adapter_display_name", adapterConfigs.findById(execution.getAdapterId())
                .map(ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity::getDisplayName)
                .orElse(execution.getAdapterId()));
        view.put("provider_type", execution.getProviderType());
        view.put("completion_mode", execution.getCompletionMode().name().toLowerCase());
        view.put("status", execution.getStatus().name().toLowerCase());
        view.put("deadline_at", execution.getDeadlineAt().toString());
        view.put("external_phase", execution.getExternalPhase());
        view.put("external_locator", execution.getExternalLocator());
        view.put("poll_count", execution.getPollCount());
        view.put("route", execution.getRoute());
        view.put("error_code", execution.getErrorCode());
        view.put("started_at", execution.getStartedAt().toString());
        view.put("finished_at", execution.getFinishedAt() == null ? null : execution.getFinishedAt().toString());
        // Сводка ответа адаптера (reason/evidence) для панели узла
        view.put("step_summary", parseJson(execution.getStepSummaryJson()));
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

    private static Map<String, Object> toExchangeView(ExternalGateExchangeEntity exchange) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", exchange.getId().toString());
        view.put("sequence_no", exchange.getSequenceNo());
        view.put("direction", exchange.getDirection().name());
        view.put("exchange_type", exchange.getExchangeType());
        view.put("duplicate_count", exchange.getDuplicateCount());
        view.put("request_method", exchange.getRequestMethod());
        view.put("request_url", exchange.getRequestUrl());
        view.put("request_headers_json", exchange.getRequestHeadersJson());
        view.put("request_body", exchange.getRequestBody());
        view.put("response_code", exchange.getResponseCode());
        view.put("response_body", exchange.getResponseBody());
        view.put("observation", exchange.getObservation());
        view.put("error_code", exchange.getErrorCode());
        view.put("duration_ms", exchange.getDurationMs());
        view.put("created_at", exchange.getCreatedAt().toString());
        return view;
    }
}

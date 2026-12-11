package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal.AppendExchangeRequest;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ExternalGateTerminalDecisionService {
    private static final Logger log = LoggerFactory.getLogger(ExternalGateTerminalDecisionService.class);

    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final ExternalGateExchangeJournal journal;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalAdapterConfigRepository adapterConfigRepository;
    private final SecretStorePort secretStore;
    private final ObjectMapper objectMapper;
    private final ExternalGateProperties properties;

    ExternalGateProviderPort.GateDecision prepareTerminalDecision(ExternalGateExecutionEntity execution,
            ExternalGateProviderPort.TerminalResult terminal, boolean ownedResolution) {
        var provider = providerRegistry.require(execution.getProviderType());
        var config = provider.parseAndValidate(bindingConfigYaml(execution));
        // Provider evidence requests are best-effort. The owned path still retries a local journal failure.
        var evidence = collectEvidence(provider, config, resolveSecret(execution), execution, terminal, ownedResolution);
        return provider.buildDecision(config, terminal, evidence);
    }

    private Map<String, ExternalGateProviderPort.ExternalGateHttpResponse> collectEvidence(
            ExternalGateProviderPort provider,
            ExternalGateProviderPort.ProviderConfig config,
            String secret,
            ExternalGateExecutionEntity execution,
            ExternalGateProviderPort.TerminalResult terminal,
            boolean ownedResolution
    ) {
        Map<String, ExternalGateProviderPort.ExternalGateHttpResponse> evidence = new LinkedHashMap<>();
        try {
            for (ExternalGateProviderPort.ExternalGateHttpRequest request :
                    provider.buildEvidenceRequests(config, terminal, secret)) {
                try {
                    ExternalGateProviderPort.ExternalGateHttpResponse response =
                            transport.execute(request, properties.getEvidenceTimeout());
                    evidence.put(request.url(), response);
                    journal.appendExchange(new AppendExchangeRequest(
                            execution.getId(),
                            ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                            evidenceType(request.url()),
                            null,
                            request.method(),
                            request.url(),
                            request.headers(),
                            request.body(),
                            response.statusCode(),
                            response.headers(),
                            response.body(),
                            "TERMINAL",
                            null,
                            null));
                } catch (RuntimeException ex) {
                    if (ownedResolution && !(ex instanceof ExternalGateTransportException)) throw ex;
                    log.warn("external_gate_evidence_failed executionId={} url={}",
                            execution.getId(), request.url(), ex);
                }
            }
            // Второй проход: провайдер мог узнать из первого (например, id упавшего
            // job gitlab-пайплайна) URL-ы artifact/trace — догружаем тем же контуром
            for (ExternalGateProviderPort.ExternalGateHttpRequest request :
                    provider.buildFollowUpEvidenceRequests(config, terminal, evidence, secret)) {
                try {
                    ExternalGateProviderPort.ExternalGateHttpResponse response =
                            transport.execute(request, properties.getEvidenceTimeout());
                    evidence.put(request.url(), response);
                    journal.appendExchange(new AppendExchangeRequest(
                            execution.getId(),
                            ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                            evidenceType(request.url()),
                            null,
                            request.method(),
                            request.url(),
                            request.headers(),
                            request.body(),
                            response.statusCode(),
                            response.headers(),
                            response.body(),
                            "TERMINAL",
                            null,
                            null));
                } catch (RuntimeException ex) {
                    if (ownedResolution && !(ex instanceof ExternalGateTransportException)) throw ex;
                    log.warn("external_gate_evidence_follow_up_failed executionId={} url={}",
                            execution.getId(), request.url(), ex);
                }
            }
        } catch (RuntimeException ex) {
            if (ownedResolution) throw ex;
            log.warn("external_gate_evidence_setup_failed executionId={}", execution.getId(), ex);
        }
        return evidence;
    }

    private static String evidenceType(String url) {
        if (url.contains("hgsdlc-gate-result.json")) {
            return "EVIDENCE_ARTIFACT";
        }
        return url.contains("testReport") ? "EVIDENCE_TEST_REPORT" : "EVIDENCE_CONSOLE";
    }

    String buildStepSummary(
            NodeModel node,
            String route,
            String resolutionSource,
            ExternalGateProviderPort.GateDecision decision
    ) {
        ObjectNode reason = objectMapper.createObjectNode();
        reason.put("code", decision.reasonCode());
        reason.put("message", decision.reasonMessage());
        reason.put("resolution_source", resolutionSource);
        if (decision.reasonDetails() != null) {
            reason.setAll((ObjectNode) decision.reasonDetails());
        }
        return buildSummaryJson(node.getId(), route, decision.reasonCode(), reason);
    }

    private String buildSummaryJson(String nodeId, String route, String reasonCode, ObjectNode reason) {
        ObjectNode summary = objectMapper.createObjectNode();
        summary.put("step_id", nodeId);
        summary.put("status", "done");
        summary.put("route", route);
        // P2-secrets: единая точка сборки step_summary (покрывает и POLL, и CALLBACK
        // пути — оба идут через resolveTerminal/applyTimeout сюда, а в TxService
        // строка только хранится). Evidence-хвосты (contract/console_excerpt/
        // trace_excerpt) несут сырые ответы внешней системы (Jenkins-лог дублирует
        // "Authorization: ...") — прогоняем каждое строковое значение reason через
        // redactBody до записи в БД и отдачи наружу. Программные поля (verdict/
        // статусы/коды) шаблонами редактора не матчатся, решения провайдеров уже
        // приняты до этой точки.
        ObjectNode redactedReason = redactTree(reason);
        ArrayNode actions = summary.putArray("actions");
        actions.add(redactedReason.path("message").asText(reasonCode));
        summary.set("reason", redactedReason);
        String json = summary.toString();
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > properties.getBodyCapBytes()) {
            // Тяжёлые вложения причины (контракт-артефакт, console-выдержка) не должны
            // раздувать step_summary до мегабайт в БД и API: режем и помечаем
            redactedReason.remove("contract");
            redactedReason.remove("console_excerpt");
            redactedReason.remove("console_truncated");
            redactedReason.put("summary_truncated", true);
            json = summary.toString();
        }
        return json;
    }

    /**
     * Копия reason с redactBody на каждом строковом листе (вложенные объекты и
     * массивы — рекурсивно). Копия, а не мутация: reasonDetails провайдера может
     * шарить узлы с деревом решения.
     */
    private ObjectNode redactTree(ObjectNode reason) {
        return (ObjectNode) redactNode(reason);
    }

    private JsonNode redactNode(JsonNode node) {
        if (node.isTextual()) {
            return TextNode.valueOf(ExternalGateRedactor.redactBody(node.asText()));
        }
        if (node.isObject()) {
            ObjectNode copy = objectMapper.createObjectNode();
            node.fields().forEachRemaining(field -> copy.set(field.getKey(), redactNode(field.getValue())));
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = objectMapper.createArrayNode();
            node.forEach(child -> copy.add(redactNode(child)));
            return copy;
        }
        return node;
    }

    String buildTimeoutSummary(ExternalGateExecutionEntity execution) {
        ObjectNode reason = objectMapper.createObjectNode();
        reason.put("code", "EXTERNAL_GATE_DEADLINE");
        reason.put("message", "External gate did not complete before deadline");
        reason.put("deadline_at", execution.getDeadlineAt().toString());
        reason.put("completion_mode", execution.getCompletionMode().name());
        if (execution.getExternalLocator() != null) {
            reason.put("last_locator", execution.getExternalLocator());
        }
        reason.put("poll_count", execution.getPollCount());
        return buildSummaryJson(execution.getNodeId(), TransitionName.ON_TIMEOUT, "EXTERNAL_GATE_DEADLINE", reason);
    }

    /** Конфиг берём из immutable binding-снапшота рана, а не из текущей конфигурации. */
    private String bindingConfigYaml(ExternalGateExecutionEntity execution) {
        return bindingRepository.findById(execution.getBindingId())
                .orElseThrow(() -> new IllegalStateException(
                        "Binding not found: " + execution.getBindingId()))
                .getConfigYaml();
    }

    /** Секрет — всегда актуальный из adapter-строки: замена токена действует сразу. */
    private String resolveSecret(ExternalGateExecutionEntity execution) {
        var adapter = adapterConfigRepository.findById(execution.getAdapterId())
                .orElseThrow(() -> new NotFoundException("External Gate adapter configuration is missing"));
        try {
            return new String(secretStore.resolve(adapter.getSecretRef()), StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            throw new SecretUnavailableException(ex);
        }
    }
    static final class SecretUnavailableException extends IllegalStateException {
        SecretUnavailableException(RuntimeException cause) {
            super("SECRET_UNAVAILABLE: " + cause.getMessage(), cause);
        }
    }

}

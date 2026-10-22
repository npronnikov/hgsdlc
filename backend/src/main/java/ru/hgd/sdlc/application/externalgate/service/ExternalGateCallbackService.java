package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Приём входящего callback. gate_id — корреляция, авторизация — одноразовый
 * bearer-токен (сравнение hash constant-time). Дедупликация по event id (или
 * хешу тела), 202 — идемпотентный ответ для повторов доставки.
 */
@Service
public class ExternalGateCallbackService {

    public enum AcceptResult {
        ACCEPTED,
        DUPLICATE,
        NON_TERMINAL
    }

    public static class CallbackRejectedException extends RuntimeException {
        private final int status;

        public CallbackRejectedException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final ExternalGateExecutionRepository executionRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalGateTxService txService;
    private final ExternalGateResolutionService resolutionService;
    private final ExternalGateProperties properties;

    public ExternalGateCallbackService(
            ExternalGateExecutionRepository executionRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalGateTxService txService,
            ExternalGateResolutionService resolutionService,
            ExternalGateProperties properties
    ) {
        this.executionRepository = executionRepository;
        this.bindingRepository = bindingRepository;
        this.providerRegistry = providerRegistry;
        this.txService = txService;
        this.resolutionService = resolutionService;
        this.properties = properties;
    }

    public record Accepted(AcceptResult result, UUID gateId, String route) {
    }

    public Accepted accept(String providerType, String authorizationHeader, String eventId, String body) {
        if (!properties.isInboundEnabled()) {
            throw new CallbackRejectedException(404, "inbound disabled");
        }
        String token = bearerToken(authorizationHeader);
        UUID gateId = parseGateId(body);
        ExternalGateExecutionEntity execution = executionRepository.findById(gateId)
                .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));

        if (execution.getCallbackTokenHash() == null) {
            throw new CallbackRejectedException(401, "gate is not in callback mode");
        }
        if (!tokenMatches(token, execution.getCallbackTokenHash())) {
            throw new CallbackRejectedException(401, "invalid callback token");
        }
        if (execution.getCallbackTokenExpiresAt() != null
                && Instant.now().isAfter(execution.getCallbackTokenExpiresAt())) {
            throw new CallbackRejectedException(410, "callback token expired");
        }
        if (execution.getStatus() == ExternalGateExecutionStatus.RESOLVED
                || execution.getStatus() == ExternalGateExecutionStatus.TIMED_OUT
                || execution.getStatus() == ExternalGateExecutionStatus.FAILED
                || execution.getStatus() == ExternalGateExecutionStatus.CANCELLED) {
            throw new CallbackRejectedException(410, "gate already terminal");
        }

        ExternalGateProviderPort provider = providerRegistry.require(execution.getProviderType());
        String configYaml = bindingRepository.findById(execution.getBindingId())
                .orElseThrow(() -> new CallbackRejectedException(410, "binding lost"))
                .getConfigYaml();
        ExternalGateProviderPort.ProviderConfig config = provider.parseAndValidate(configYaml);

        // Колонка dedupe_key — varchar(200): чужой event-id произвольной длины не должен
        // ронять вставку констрейнтом (500 вместо идемпотентного 202)
        String dedupeKey = eventId != null && !eventId.isBlank()
                ? eventId.substring(0, Math.min(eventId.length(), 200))
                : ExternalGateRedactor.sha256Hex(body == null ? "" : body);

        ExternalGateProviderPort.CallbackOutcome outcome;
        try {
            outcome = provider.parseCallback(config, body, eventId);
        } catch (ValidationException ex) {
            throw new CallbackRejectedException(400, "invalid callback payload: " + ex.getMessage());
        }

        if (outcome instanceof ExternalGateProviderPort.CallbackIgnored ignored) {
            var exchangeIgnored = txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
                    execution.getId(), ExternalGateExchangeDirection.INBOUND, "CALLBACK", dedupeKey,
                    "POST", "/api/external-gates/callback/" + providerType,
                    Map.of("Authorization", "<redacted>"), body,
                    202, Map.of(), "{\"accepted\":true}", "PENDING", null, null));
            boolean duplicateIgnored = exchangeIgnored.getDuplicateCount() > 0;
            return new Accepted(
                    duplicateIgnored ? AcceptResult.DUPLICATE : AcceptResult.NON_TERMINAL,
                    execution.getId(), null);
        }

        ExternalGateProviderPort.CallbackTerminal terminal =
                (ExternalGateProviderPort.CallbackTerminal) outcome;
        var exchange = txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
                execution.getId(), ExternalGateExchangeDirection.INBOUND, "CALLBACK", dedupeKey,
                "POST", "/api/external-gates/callback/" + providerType,
                Map.of("Authorization", "<redacted>"), body,
                202, Map.of(), "{\"accepted\":true}", "TERMINAL", null, null));
        boolean duplicate = exchange.getDuplicateCount() > 0;
        if (duplicate) {
            return new Accepted(AcceptResult.DUPLICATE, execution.getId(), execution.getRoute());
        }
        resolutionService.resolveTerminal(execution.getId(), terminal.terminal(), "CALLBACK", exchange.getId());
        return new Accepted(AcceptResult.ACCEPTED, execution.getId(), "terminal");
    }

    private static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            throw new CallbackRejectedException(401, "missing bearer token");
        }
        return authorizationHeader.substring("Bearer ".length()).trim();
    }

    private static UUID parseGateId(String body) {
        try {
            String raw = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(body == null ? "" : body)
                    .path("gate_id")
                    .asText(null);
            if (raw == null) {
                throw new CallbackRejectedException(404, "gate_id missing");
            }
            return UUID.fromString(raw);
        } catch (CallbackRejectedException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CallbackRejectedException(400, "malformed payload");
        }
    }

    /** Constant-time сравнение SHA-256 хешей токена. */
    private static boolean tokenMatches(String token, String expectedHashHex) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] actual = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            byte[] expected = hexToBytes(expectedHashHex);
            return MessageDigest.isEqual(actual, expected);
        } catch (Exception ex) {
            return false;
        }
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }
}

package ru.hgd.sdlc.adapters.rest.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;

import java.util.Map;
import java.util.UUID;

/**
 * Публичный endpoint приёма callback от внешних систем. permitAll в SecurityConfig:
 * авторизация — одноразовый bearer-токен конкретного GateExecution, а не сессия.
 * Коды: 202 принято/дубль, 400 битый payload, 401 неверный токен, 404 неизвестный
 * гейт, 410 терминальный/просроченный.
 */
@RestController
@RequiredArgsConstructor
public class ExternalGateCallbackController {

    private final ExternalGateCallbackService callbackService;
    private final ExternalGateProperties properties;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @PostMapping("/api/external-gates/callback/{providerType}")
    public ResponseEntity<Map<String, Object>> callback(
            @PathVariable String providerType,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-HGSDLC-Event-Id", required = false) String eventId,
            @org.springframework.security.core.annotation.AuthenticationPrincipal
                ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal apiKeyPrincipal,
            jakarta.servlet.http.HttpServletRequest request
    ) throws java.io.IOException {
        // Читаем тело сами с жёстким потолком: @RequestBody буферизует весь payload
        int cap = properties.getInboundBodyCapBytes();
        byte[] raw = request.getInputStream().readNBytes(cap + 1);
        if (raw.length > cap) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("accepted", false, "error", "body too large"));
        }
        String body = raw.length == 0 ? null : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        try {
            ExternalGateCallbackService.Accepted accepted = callbackService.accept(
                    providerType, authorization, eventId, body,
                    toApiKeyAuth(apiKeyPrincipal));
            return ResponseEntity.accepted().body(Map.of(
                    "accepted", true,
                    "result", accepted.result().name().toLowerCase(),
                    "gate_id", accepted.gateId().toString()));
        } catch (ExternalGateCallbackService.CallbackRejectedException ex) {
            HttpStatus status = HttpStatus.resolve(ex.status()) == null
                    ? HttpStatus.BAD_REQUEST
                    : HttpStatus.valueOf(ex.status());
            return ResponseEntity.status(status)
                    .body(Map.of("accepted", false, "error", ex.getMessage()));
        }
    }

    /**
     * Generic-колбек режима CALLBACK: тело {status, details} без привязки к
     * протоколу конкретного провайдера. status success → on_success,
     * failure/failed → on_rework, прочие — фиксация без перехода. Ответ 202
     * во всех «принятых» случаях (идемпотентность повторов доставки).
     */
    private static ExternalGateCallbackService.ApiKeyAuth toApiKeyAuth(
            ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal principal
    ) {
        return principal == null ? null
                : new ExternalGateCallbackService.ApiKeyAuth(
                        principal.apiKey().getId(), principal.apiKey().getAllowedProjectIds());
    }

    @PostMapping("/api/external-gates/callback/{runId}/{gateId}")
    public ResponseEntity<Map<String, Object>> genericCallback(
            @PathVariable UUID runId,
            @PathVariable UUID gateId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-HGSDLC-Event-Id", required = false) String eventId,
            @org.springframework.security.core.annotation.AuthenticationPrincipal
                ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal apiKeyPrincipal,
            jakarta.servlet.http.HttpServletRequest request
    ) throws java.io.IOException {
        int cap = properties.getInboundBodyCapBytes();
        byte[] raw = request.getInputStream().readNBytes(cap + 1);
        if (raw.length > cap) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("accepted", false, "error", "body too large"));
        }
        String body = raw.length == 0 ? null : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        String status;
        Object details;
        try {
            com.fasterxml.jackson.databind.JsonNode node = body == null ? null : objectMapper.readTree(body);
            status = node == null ? null : node.path("status").asText(null);
            details = node == null || node.path("details").isMissingNode() || node.path("details").isNull()
                    ? null : node.path("details");
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("accepted", false, "error", "invalid json"));
        }
        try {
            ExternalGateCallbackService.Accepted accepted = callbackService.acceptGeneric(
                    runId, gateId, authorization, eventId, status, details,
                    toApiKeyAuth(apiKeyPrincipal),
                    body);
            return ResponseEntity.accepted().body(Map.of(
                    "accepted", true,
                    "result", accepted.result().name().toLowerCase(),
                    "gate_id", accepted.gateId().toString()));
        } catch (ExternalGateCallbackService.CallbackRejectedException ex) {
            HttpStatus httpStatus = HttpStatus.resolve(ex.status()) == null
                    ? HttpStatus.BAD_REQUEST
                    : HttpStatus.valueOf(ex.status());
            return ResponseEntity.status(httpStatus)
                    .body(Map.of("accepted", false, "error", ex.getMessage()));
        }
    }
}

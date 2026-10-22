package ru.hgd.sdlc.adapters.rest.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;

import java.util.Map;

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

    @PostMapping("/api/external-gates/callback/{providerType}")
    public ResponseEntity<Map<String, Object>> callback(
            @PathVariable String providerType,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-HGSDLC-Event-Id", required = false) String eventId,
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
            ExternalGateCallbackService.Accepted accepted =
                    callbackService.accept(providerType, authorization, eventId, body);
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
}

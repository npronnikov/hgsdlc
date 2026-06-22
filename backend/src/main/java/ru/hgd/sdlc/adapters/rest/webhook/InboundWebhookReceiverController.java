package ru.hgd.sdlc.adapters.rest.webhook;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.PlainApiResponse;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal;
import ru.hgd.sdlc.application.webhook.service.HookReceiverService;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/webhooks/in")
public class InboundWebhookReceiverController {
    private static final Logger log = LoggerFactory.getLogger(InboundWebhookReceiverController.class);
    private final HookReceiverService receiverService;

    public InboundWebhookReceiverController(HookReceiverService receiverService) {
        this.receiverService = receiverService;
    }

    @PostMapping("/{name}")
    public FlatInboundResponse receiveInbound(
            @PathVariable String name,
            @RequestBody(required = false) InboundReceiveRequest request,
            @AuthenticationPrincipal ApiKeyPrincipal principal
    ) {
        receiverService.receive(
                name,
                request == null ? null : new HookReceiverService.InboundPayload(
                        request.runId(),
                        request.value(),
                        request.payload()
                ),
                principal != null
        );
        return FlatInboundResponse.ok();
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<FlatInboundResponse> handleValidation(ValidationException ex) {
        return flatError(HttpStatus.BAD_REQUEST, "validation_error", ex.getMessage());
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<FlatInboundResponse> handleNotFound(NotFoundException ex) {
        return flatError(HttpStatus.NOT_FOUND, "not_found", ex.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<FlatInboundResponse> handleUnreadableBody() {
        return flatError(HttpStatus.BAD_REQUEST, "validation_error", "Invalid request body");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<FlatInboundResponse> handleUnhandled(Exception ex) {
        log.error("request_failed error_code=internal_error handler=inbound_webhook", ex);
        return flatError(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "Internal server error");
    }

    private ResponseEntity<FlatInboundResponse> flatError(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(FlatInboundResponse.error(code, message));
    }

    public record InboundReceiveRequest(
            @JsonProperty("runId") UUID runId,
            @JsonProperty("value") String value,
            @JsonProperty("payload") Map<String, Object> payload
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FlatInboundResponse(
            @JsonProperty("status") String status,
            @JsonProperty("timestamp") Instant timestamp,
            @JsonProperty("updated") Boolean updated,
            @JsonProperty("code") String code,
            @JsonProperty("message") String message
    ) implements PlainApiResponse {
        static FlatInboundResponse ok() {
            return new FlatInboundResponse("ok", Instant.now(), true, null, null);
        }

        static FlatInboundResponse error(String code, String message) {
            return new FlatInboundResponse("error", Instant.now(), null, code, message);
        }
    }
}

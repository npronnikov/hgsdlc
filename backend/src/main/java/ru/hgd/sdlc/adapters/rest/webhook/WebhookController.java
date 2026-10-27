package ru.hgd.sdlc.adapters.rest.webhook;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.application.webhook.service.HookManagementService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class WebhookController {
    private final HookManagementService managementService;
    private final WebhookRepository webhookRepository;
    private final ObjectMapper objectMapper;

    public WebhookController(
            HookManagementService managementService,
            WebhookRepository webhookRepository,
            ObjectMapper objectMapper
    ) {
        this.managementService = managementService;
        this.webhookRepository = webhookRepository;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/webhooks/settings")
    public WebhookSettingsResponse getSettings() {
        return WebhookSettingsResponse.from(managementService.settings());
    }

    @PutMapping("/webhooks/settings")
    public WebhookSettingsResponse updateSettings(
            @RequestBody WebhookSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        var settings = managementService.updateSettings(
                request == null ? null : request.outboundEnabled(),
                user == null ? "system" : user.getUsername()
        );
        return WebhookSettingsResponse.from(settings);
    }

    @GetMapping("/webhooks/outbound")
    public List<OutboundHookResponse> listOutbound() {
        return managementService.listOutbound().stream().map(OutboundHookResponse::from).toList();
    }

    @PostMapping("/webhooks/outbound")
    @ResponseStatus(HttpStatus.CREATED)
    public OutboundHookResponse createOutbound(@RequestBody OutboundHookRequest request) {
        return OutboundHookResponse.from(managementService.createOutbound(
                request.name(),
                request.displayName(),
                request.url(),
                request.method(),
                request.event(),
                request.headerName(),
                request.token()
        ));
    }

    @GetMapping("/webhooks/outbound/{id}")
    public OutboundHookResponse getOutbound(@PathVariable UUID id) {
        return OutboundHookResponse.from(managementService.getOutbound(id));
    }

    @PutMapping("/webhooks/outbound/{id}")
    public OutboundHookResponse updateOutbound(@PathVariable UUID id, @RequestBody OutboundHookRequest request) {
        return OutboundHookResponse.from(managementService.updateOutbound(
                id,
                request.name(),
                request.displayName(),
                request.url(),
                request.method(),
                request.event(),
                request.headerName(),
                request.token()
        ));
    }

    @DeleteMapping("/webhooks/outbound/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteOutbound(@PathVariable UUID id) {
        managementService.deleteOutbound(id);
    }



    @GetMapping("/runs/{runId}/outbound-records")
    public List<OutboundHookRecordResponse> listRunOutboundRecords(@PathVariable UUID runId) {
        return webhookRepository.findOutboundHookRecords(runId).stream()
                .map(this::toOutboundRecordResponse)
                .toList();
    }


    private OutboundHookRecordResponse toOutboundRecordResponse(OutboundHookRecordEntity entity) {
        OutboundHookEntity hook = webhookRepository.findOutboundHookById(entity.getHookId())
                .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + entity.getHookId()));
        return new OutboundHookRecordResponse(
                entity.getId(),
                entity.getRunId(),
                entity.getHookId(),
                hook.getName(),
                entity.getEvent().name(),
                parseJson(entity.getPayloadJson()),
                entity.getHttpStatus(),
                entity.getError(),
                entity.getFiredAt()
        );
    }

    private Object parseJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, Object.class);
        } catch (Exception ex) {
            return rawJson;
        }
    }

    public record WebhookSettingsRequest(
            @JsonProperty("outbound_enabled") Boolean outboundEnabled
    ) {}

    public record WebhookSettingsResponse(
            @JsonProperty("outbound_enabled") boolean outboundEnabled
    ) {
        static WebhookSettingsResponse from(HookManagementService.WebhookSettings settings) {
            return new WebhookSettingsResponse(settings.outboundEnabled());
        }
    }

    public record OutboundHookRequest(
            @JsonProperty("name") String name,
            @JsonProperty("display_name") String displayName,
            @JsonProperty("url") String url,
            @JsonProperty("method") String method,
            @JsonProperty("event") String event,
            @JsonProperty("header_name") String headerName,
            @JsonProperty("token") String token
    ) {}

    public record OutboundHookResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("display_name") String displayName,
            @JsonProperty("url") String url,
            @JsonProperty("method") String method,
            @JsonProperty("event") String event,
            @JsonProperty("header_name") String headerName,
            @JsonProperty("token_masked") boolean tokenMasked,
            @JsonProperty("created_at") Instant createdAt
    ) {
        static OutboundHookResponse from(OutboundHookEntity entity) {
            return new OutboundHookResponse(
                    entity.getId(),
                    entity.getName(),
                    entity.getDisplayName(),
                    entity.getUrl(),
                    entity.getMethod(),
                    entity.getEvent().name(),
                    entity.getHeaderName(),
                    entity.getToken() != null && !entity.getToken().isBlank(),
                    entity.getCreatedAt()
            );
        }
    }


    public record OutboundHookRecordResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("hook_id") UUID hookId,
            @JsonProperty("hook_name") String hookName,
            @JsonProperty("event") String event,
            @JsonProperty("payload") Object payload,
            @JsonProperty("http_status") Integer httpStatus,
            @JsonProperty("error") String error,
            @JsonProperty("fired_at") Instant firedAt
    ) {}
}

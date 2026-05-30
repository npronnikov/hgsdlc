package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.webhook.RunInboundHookEntity;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class HookReceiverService {
    private final HookManagementService hookManagementService;
    private final WebhookRepository webhookRepository;
    private final ExecutionRunRepository runs;
    private final ObjectMapper objectMapper;

    public HookReceiverService(
            HookManagementService hookManagementService,
            WebhookRepository webhookRepository,
            ExecutionRunRepository runs,
            ObjectMapper objectMapper
    ) {
        this.hookManagementService = hookManagementService;
        this.webhookRepository = webhookRepository;
        this.runs = runs;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public RunInboundHookEntity receive(String hookName, InboundPayload payload, boolean apiKeyAuthenticated) {
        if (!hookManagementService.isInboundEnabled()) {
            throw new ValidationException("Inbound webhooks are disabled");
        }
        var hook = webhookRepository.findInboundHookByName(hookName)
                .orElseThrow(() -> new NotFoundException("Inbound hook not found: " + hookName));
        if (hook.isRequireApiKey() && !apiKeyAuthenticated) {
            throw new ValidationException("API key is required for inbound hook: " + hookName);
        }
        if (payload == null || payload.runId() == null) {
            throw new ValidationException("runId is required");
        }
        runs.findById(payload.runId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + payload.runId()));

        Instant now = Instant.now();
        RunInboundHookEntity entity = webhookRepository.findRunInboundHook(payload.runId(), hook.getId())
                .orElseGet(() -> RunInboundHookEntity.builder()
                        .id(UUID.randomUUID())
                        .runId(payload.runId())
                        .hookId(hook.getId())
                        .build());
        entity.setValue(payload.value());
        entity.setPayloadJson(toJson(payload.payload()));
        entity.setUpdatedAt(now);
        return webhookRepository.saveRunInboundHook(entity);
    }

    private String toJson(Map<String, Object> value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("payload must be valid JSON");
        }
    }

    public record InboundPayload(
            UUID runId,
            String value,
            Map<String, Object> payload
    ) {}
}

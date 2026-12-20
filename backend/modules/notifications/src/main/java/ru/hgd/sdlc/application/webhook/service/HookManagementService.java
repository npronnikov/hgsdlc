package ru.hgd.sdlc.application.webhook.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class HookManagementService implements WebhookUseCase {
    private final WebhookRepository webhookRepository;
    private final NotificationContext context;

    public HookManagementService(
            WebhookRepository webhookRepository,
            NotificationContext context
    ) {
        this.webhookRepository = webhookRepository;
        this.context = context;
    }

    public List<HookView> listOutbound(UUID projectId) {
        requireProject(projectId);
        return webhookRepository.findOutboundHooksByProjectId(projectId).stream().map(this::view).toList();
    }

    @Transactional
    public HookView createOutbound(
            UUID projectId,
            String name,
            String displayName,
            String url,
            String method,
            String event,
            String headerName,
            String token
    ) {
        requireProject(projectId);
        String normalizedName = normalizeName(name);
        webhookRepository.findOutboundHookByProjectIdAndName(projectId, normalizedName).ifPresent(existing -> {
            throw new ValidationException("Outbound hook already exists: " + normalizedName);
        });
        OutboundHookEntity entity = OutboundHookEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .name(normalizedName)
                .displayName(nonBlank(displayName, "display_name"))
                .url(nonBlank(url, "url"))
                .method(normalizeMethod(method))
                .event(parseEvent(event))
                .headerName(normalizeHeaderName(headerName))
                .token(TextUtil.trimToNull(token))
                .createdAt(Instant.now())
                .build();
        return view(webhookRepository.saveOutboundHook(entity));
    }

    public HookView getOutbound(UUID projectId, UUID id) {
        return view(requireHook(projectId, id));
    }

    private OutboundHookEntity requireHook(UUID projectId, UUID id) {
        requireProject(projectId);
        return webhookRepository.findOutboundHookById(id)
                .filter(hook -> projectId.equals(hook.getProjectId()))
                .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + id));
    }

    private OutboundHookEntity requireHookForUpdate(UUID projectId, UUID id) {
        requireProject(projectId);
        // Compare and change the name under the same lock as the FK checks of new deliveries.
        return webhookRepository.findOutboundHookForUpdate(projectId, id)
                .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + id));
    }

    @Transactional
    public HookView updateOutbound(
            UUID projectId,
            UUID id,
            String name,
            String displayName,
            String url,
            String method,
            String event,
            String headerName,
            String token
    ) {
        OutboundHookEntity entity = requireHookForUpdate(projectId, id);
        String normalizedName = normalizeName(name);
        webhookRepository.findOutboundHookByProjectIdAndName(projectId, normalizedName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("Outbound hook already exists: " + normalizedName);
                });
        if (!normalizedName.equals(entity.getName())) {
            webhookRepository.invalidateOutboundHookRecords(id);
        }
        entity.setName(normalizedName);
        entity.setDisplayName(nonBlank(displayName, "display_name"));
        entity.setUrl(nonBlank(url, "url"));
        entity.setMethod(normalizeMethod(method));
        entity.setEvent(parseEvent(event));
        entity.setHeaderName(normalizeHeaderName(headerName));
        entity.setToken(TextUtil.trimToNull(token));
        return view(webhookRepository.saveOutboundHook(entity));
    }

    @Transactional
    public void deleteOutbound(UUID projectId, UUID id) {
        webhookRepository.deleteOutboundHook(requireHookForUpdate(projectId, id));
    }

    public WebhookSettings settings(UUID projectId) {
        return new WebhookSettings(requireProject(projectId).outboundEnabled());
    }

    @Transactional
    public WebhookSettings updateSettings(UUID projectId, boolean outboundEnabled) {
        return new WebhookSettings(context.updateOutboundEnabled(projectId, outboundEnabled).outboundEnabled());
    }

    private NotificationContext.ProjectSettings requireProject(UUID projectId) {
        return context.findProject(projectId).orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    @Override public List<DeliveryRecord> listRecords(UUID runId) {
        return webhookRepository.findOutboundHookRecords(runId).stream().map(record -> {
            var hook = webhookRepository.findOutboundHookById(record.getHookId())
                    .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + record.getHookId()));
            return new DeliveryRecord(record.getId(), record.getRunId(), record.getHookId(), hook.getName(),
                    record.getEvent().name(), record.getPayloadJson(), record.getHttpStatus(),
                    record.getError(), record.getFiredAt());
        }).toList();
    }

    private HookView view(OutboundHookEntity hook) {
        return new HookView(hook.getId(), hook.getName(), hook.getDisplayName(), hook.getUrl(), hook.getMethod(),
                hook.getEvent().name(), hook.getHeaderName(), hook.getToken() != null && !hook.getToken().isBlank(),
                hook.getCreatedAt());
    }

    private String normalizeName(String value) {
        String normalized = nonBlank(value, "name");
        if (!normalized.matches("[a-z][a-z_-]*[a-z]")) {
            throw new ValidationException("name must contain only lowercase letters, '_' or '-' and start/end with a letter");
        }
        return normalized;
    }

    private String normalizeMethod(String value) {
        String normalized = nonBlank(value == null ? "POST" : value, "method").toUpperCase(Locale.ROOT);
        if (!List.of("POST", "GET", "PUT").contains(normalized)) {
            throw new ValidationException("method must be POST, GET or PUT");
        }
        return normalized;
    }

    private WebhookEvent parseEvent(String value) {
        try {
            return WebhookEvent.valueOf(nonBlank(value, "event").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported webhook event: " + value);
        }
    }

    private String normalizeHeaderName(String value) {
        String normalized = TextUtil.trimToNull(value);
        if (normalized == null) {
            return "Authorization";
        }
        if (!normalized.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+")) {
            throw new ValidationException("header_name must be a valid HTTP header name");
        }
        return normalized;
    }

    private String nonBlank(String value, String field) {
        String trimmed = TextUtil.trimToNull(value);
        if (trimmed == null) {
            throw new ValidationException(field + " is required");
        }
        return trimmed;
    }

}

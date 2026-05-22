package ru.hgd.sdlc.application.webhook.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.InboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class HookManagementService {
    public static final String INBOUND_ENABLED_KEY = "webhooks.inbound.enabled";
    public static final String OUTBOUND_ENABLED_KEY = "webhooks.outbound.enabled";

    private final WebhookRepository webhookRepository;
    private final SystemSettingStore settings;

    public HookManagementService(
            WebhookRepository webhookRepository,
            SystemSettingStore settings
    ) {
        this.webhookRepository = webhookRepository;
        this.settings = settings;
    }

    public List<OutboundHookEntity> listOutbound() {
        return webhookRepository.findAllOutboundHooks();
    }

    @Transactional
    public OutboundHookEntity createOutbound(
            String name,
            String displayName,
            String url,
            String method,
            String event,
            String headerName,
            String token
    ) {
        String normalizedName = normalizeName(name);
        webhookRepository.findOutboundHookByName(normalizedName).ifPresent(existing -> {
            throw new ValidationException("Outbound hook already exists: " + normalizedName);
        });
        OutboundHookEntity entity = OutboundHookEntity.builder()
                .id(UUID.randomUUID())
                .name(normalizedName)
                .displayName(nonBlank(displayName, "display_name"))
                .url(nonBlank(url, "url"))
                .method(normalizeMethod(method))
                .event(parseEvent(event))
                .headerName(normalizeHeaderName(headerName))
                .token(TextUtil.trimToNull(token))
                .createdAt(Instant.now())
                .build();
        return webhookRepository.saveOutboundHook(entity);
    }

    public OutboundHookEntity getOutbound(UUID id) {
        return webhookRepository.findOutboundHookById(id).orElseThrow(() -> new NotFoundException("Outbound hook not found: " + id));
    }

    @Transactional
    public OutboundHookEntity updateOutbound(
            UUID id,
            String name,
            String displayName,
            String url,
            String method,
            String event,
            String headerName,
            String token
    ) {
        OutboundHookEntity entity = getOutbound(id);
        String normalizedName = normalizeName(name);
        webhookRepository.findOutboundHookByName(normalizedName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("Outbound hook already exists: " + normalizedName);
                });
        entity.setName(normalizedName);
        entity.setDisplayName(nonBlank(displayName, "display_name"));
        entity.setUrl(nonBlank(url, "url"));
        entity.setMethod(normalizeMethod(method));
        entity.setEvent(parseEvent(event));
        entity.setHeaderName(normalizeHeaderName(headerName));
        entity.setToken(TextUtil.trimToNull(token));
        return webhookRepository.saveOutboundHook(entity);
    }

    @Transactional
    public void deleteOutbound(UUID id) {
        webhookRepository.deleteOutboundHook(getOutbound(id));
    }

    public List<InboundHookEntity> listInbound() {
        return webhookRepository.findAllInboundHooks();
    }

    @Transactional
    public InboundHookEntity createInbound(String name, String displayName, boolean requireApiKey) {
        String normalizedName = normalizeName(name);
        webhookRepository.findInboundHookByName(normalizedName).ifPresent(existing -> {
            throw new ValidationException("Inbound hook already exists: " + normalizedName);
        });
        return webhookRepository.saveInboundHook(InboundHookEntity.builder()
                .id(UUID.randomUUID())
                .name(normalizedName)
                .displayName(nonBlank(displayName, "display_name"))
                .requireApiKey(requireApiKey)
                .createdAt(Instant.now())
                .build());
    }

    public InboundHookEntity getInbound(UUID id) {
        return webhookRepository.findInboundHookById(id).orElseThrow(() -> new NotFoundException("Inbound hook not found: " + id));
    }

    @Transactional
    public InboundHookEntity updateInbound(UUID id, String name, String displayName, boolean requireApiKey) {
        InboundHookEntity entity = getInbound(id);
        String normalizedName = normalizeName(name);
        webhookRepository.findInboundHookByName(normalizedName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("Inbound hook already exists: " + normalizedName);
                });
        entity.setName(normalizedName);
        entity.setDisplayName(nonBlank(displayName, "display_name"));
        entity.setRequireApiKey(requireApiKey);
        return webhookRepository.saveInboundHook(entity);
    }

    @Transactional
    public void deleteInbound(UUID id) {
        webhookRepository.deleteInboundHook(getInbound(id));
    }

    public WebhookSettings settings() {
        return new WebhookSettings(isInboundEnabled(), isOutboundEnabled());
    }

    @Transactional
    public WebhookSettings updateSettings(Boolean inboundEnabled, Boolean outboundEnabled, String actorId) {
        if (inboundEnabled != null) {
            settings.upsert(INBOUND_ENABLED_KEY, Boolean.toString(inboundEnabled), actorId);
        }
        if (outboundEnabled != null) {
            settings.upsert(OUTBOUND_ENABLED_KEY, Boolean.toString(outboundEnabled), actorId);
        }
        return settings();
    }

    public boolean isInboundEnabled() {
        return settings.findSetting(INBOUND_ENABLED_KEY)
                .map(value -> Boolean.parseBoolean(value.getSettingValue()))
                .orElse(false);
    }

    public boolean isOutboundEnabled() {
        return settings.findSetting(OUTBOUND_ENABLED_KEY)
                .map(value -> Boolean.parseBoolean(value.getSettingValue()))
                .orElse(false);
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

    public record WebhookSettings(boolean inboundEnabled, boolean outboundEnabled) {}
}

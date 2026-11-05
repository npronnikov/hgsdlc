package ru.hgd.sdlc.application.webhook.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class HookManagementService {
    private final WebhookRepository webhookRepository;
    private final ProjectRepository projects;

    public HookManagementService(
            WebhookRepository webhookRepository,
            ProjectRepository projects
    ) {
        this.webhookRepository = webhookRepository;
        this.projects = projects;
    }

    public List<OutboundHookEntity> listOutbound(UUID projectId) {
        requireProject(projectId);
        return webhookRepository.findOutboundHooksByProjectId(projectId);
    }

    @Transactional
    public OutboundHookEntity createOutbound(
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
        validateStorage(entity);
        try {
            return webhookRepository.saveOutboundHook(entity);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw classifyNameConflict(ex, normalizedName);
        }
    }

    /**
     * P02: только известное ограничение uq_outbound_hook_project_name
     * (конкурентный create того же имени в проекте) становится конфликтом;
     * неизвестные integrity-сбои не маскируются.
     */
    private RuntimeException classifyNameConflict(
            org.springframework.dao.DataIntegrityViolationException ex, String name) {
        Throwable root = ex.getMostSpecificCause();
        String detail = root.getMessage() == null
                ? ""
                : root.getMessage().toLowerCase(java.util.Locale.ROOT);
        if (detail.contains("uq_outbound_hook_project_name")) {
            return new ru.hgd.sdlc.domain.shared.ConflictException(
                    "Outbound hook already exists: " + name);
        }
        throw ex;
    }

    public OutboundHookEntity getOutbound(UUID projectId, UUID id) {
        requireProject(projectId);
        return webhookRepository.findOutboundHookById(id)
                .filter(hook -> projectId.equals(hook.getProjectId()))
                .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + id));
    }

    @Transactional
    public OutboundHookEntity updateOutbound(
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
        OutboundHookEntity entity = getOutbound(projectId, id);
        String normalizedName = normalizeName(name);
        webhookRepository.findOutboundHookByProjectIdAndName(projectId, normalizedName)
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
        validateStorage(entity);
        try {
            return webhookRepository.saveOutboundHook(entity);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw classifyNameConflict(ex, normalizedName);
        }
    }

    /** V08: name/header_name 128, display_name 255, url/token 2048 — до записи; токен не отражается. */
    private void validateStorage(OutboundHookEntity entity) {
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/name", "name", entity.getName(), 128);
        CatalogStorageRules.text(storage, "/display_name", "display_name", entity.getDisplayName(), 255);
        CatalogStorageRules.text(storage, "/url", "url", entity.getUrl(), 2048);
        CatalogStorageRules.text(storage, "/header_name", "header_name", entity.getHeaderName(), 128);
        CatalogStorageRules.text(storage, "/token", "token", entity.getToken(), 2048);
        storage.throwIfAny();
    }

    @Transactional
    public void deleteOutbound(UUID projectId, UUID id) {
        webhookRepository.deleteOutboundHook(getOutbound(projectId, id));
    }

    public WebhookSettings settings(UUID projectId) {
        return new WebhookSettings(requireProject(projectId).isOutboundWebhooksEnabled());
    }

    @Transactional
    public WebhookSettings updateSettings(UUID projectId, boolean outboundEnabled) {
        Project project = requireProject(projectId);
        if (project.isOutboundWebhooksEnabled() != outboundEnabled) {
            project.setOutboundWebhooksEnabled(outboundEnabled);
            project.setUpdatedAt(Instant.now());
            projects.save(project);
        }
        return new WebhookSettings(project.isOutboundWebhooksEnabled());
    }

    public boolean isOutboundEnabled(UUID projectId) {
        return projects.findById(projectId)
                .map(Project::isOutboundWebhooksEnabled)
                .orElse(false);
    }

    private Project requireProject(UUID projectId) {
        return projects.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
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

    public record WebhookSettings(boolean outboundEnabled) {}
}

package ru.hgd.sdlc.adapters.rest.externalgate;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Управление конфигурациями внешних адаптеров в настройках проекта.
 * Секрет — write-only: в ответах только булев факт его наличия, никогда значение.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/external-gates/adapters")
public class ExternalGateAdapterController {

    private final ExternalAdapterConfigService configService;
    private final AuthorizationService authorizationService;
    private final ExternalGateProperties properties;

    public ExternalGateAdapterController(ExternalAdapterConfigService configService, AuthorizationService authorizationService,
            ExternalGateProperties properties) {
        this.configService = configService;
        this.authorizationService = authorizationService;
        this.properties = properties;
    }

    @GetMapping("/callback-info")
    public Map<String, Object> callbackInfo(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        return Map.of("public_base_url", properties.getPublicBaseUrl() == null ? "" : properties.getPublicBaseUrl());
    }

    public record CreateAdapterRequest(
            String providerType,
            String displayName,
            String configYaml,
            String secretInput,
            Boolean activate,
            @com.fasterxml.jackson.annotation.JsonProperty("completion_mode") String completionMode,
            @com.fasterxml.jackson.annotation.JsonProperty("completion_timeout_seconds") Integer completionTimeoutSeconds,
            @com.fasterxml.jackson.annotation.JsonProperty("poll_interval_seconds") Integer pollIntervalSeconds
    ) {
    }

    public record UpdateAdapterRequest(
            String displayName,
            String configYaml,
            String secretInput,
            String status,
            @com.fasterxml.jackson.annotation.JsonProperty("completion_mode") String completionMode,
            @com.fasterxml.jackson.annotation.JsonProperty("completion_timeout_seconds") Integer completionTimeoutSeconds,
            @com.fasterxml.jackson.annotation.JsonProperty("poll_interval_seconds") Integer pollIntervalSeconds
    ) {
    }

    @GetMapping
    public List<Map<String, Object>> list(
            @org.springframework.web.bind.annotation.PathVariable UUID projectId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        return configService.listByProject(projectId).stream().map(ExternalGateAdapterController::toView).toList();
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID projectId, @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        ExternalAdapterConfigEntity entity = configService.get(id);
        if (!entity.getProjectId().equals(projectId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return toView(entity);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@PathVariable UUID projectId,
            @RequestBody CreateAdapterRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        var result = configService.createWithToken(new ExternalAdapterConfigService.CreateCommand(
                projectId,
                request.providerType(),
                request.displayName(),
                request.configYaml(),
                request.secretInput(),
                Boolean.TRUE.equals(request.activate()),
                parseCompletionMode(request.completionMode()),
                request.completionTimeoutSeconds(),
                request.pollIntervalSeconds()));
        return mutationResponse(result, HttpStatus201());
    }

    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> update(@PathVariable UUID projectId, @PathVariable String id,
            @RequestBody UpdateAdapterRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        ExternalAdapterConfigEntity existing = configService.get(id);
        if (!existing.getProjectId().equals(projectId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return mutationResponse(configService.updateWithToken(id, new ExternalAdapterConfigService.UpdateCommand(
                request.displayName(),
                request.configYaml(),
                request.secretInput(),
                parseStatus(request.status()),
                parseCompletionMode(request.completionMode()),
                request.completionTimeoutSeconds(),
                request.pollIntervalSeconds())), org.springframework.http.HttpStatus.OK);
    }

    @PostMapping("/{id}/callback-token/rotate")
    public ResponseEntity<Map<String, Object>> rotate(@PathVariable UUID projectId, @PathVariable String id,
            @AuthenticationPrincipal User user) {
        requireOwned(projectId, id, user);
        return mutationResponse(configService.rotateCallbackToken(id), org.springframework.http.HttpStatus.OK);
    }

    private void requireOwned(UUID projectId, String id, User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        if (!configService.get(id).getProjectId().equals(projectId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
    }

    private static ResponseEntity<Map<String, Object>> mutationResponse(
            ExternalAdapterConfigService.MutationResult result, org.springframework.http.HttpStatus status) {
        Map<String, Object> view = toView(result.adapter());
        if (result.callbackTokenOnce() != null) {
            view.put("callback_token", result.callbackTokenOnce());
            return ResponseEntity.status(status).cacheControl(org.springframework.http.CacheControl.noStore()).body(view);
        }
        return ResponseEntity.status(status).body(view);
    }

    @PostMapping("/{id}/test-connection")
    public ExternalAdapterConfigService.TestConnectionResult testConnection(@PathVariable UUID projectId,
            @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        ExternalAdapterConfigEntity existing = configService.get(id);
        if (!existing.getProjectId().equals(projectId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return configService.testConnection(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId, @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectExternalGateManage(projectId, user);
        configService.delete(projectId, id);
        return ResponseEntity.noContent().build();
    }

    private static org.springframework.http.HttpStatus HttpStatus201() {
        return org.springframework.http.HttpStatus.CREATED;
    }

    private static ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unknown adapter status: " + status);
        }
    }

    private static ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode parseCompletionMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return null;
        }
        try {
            return ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode
                    .valueOf(mode.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("completion_mode must be POLLING or CALLBACK");
        }
    }

    private static Map<String, Object> toView(ExternalAdapterConfigEntity entity) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", entity.getId());
        view.put("project_id", entity.getProjectId().toString());
        view.put("provider_type", entity.getProviderType());
        view.put("display_name", entity.getDisplayName());
        view.put("config_yaml", entity.getConfigYaml());
        view.put("config_sha256", entity.getConfigSha256());
        view.put("secret_configured", true);
        view.put("status", entity.getStatus().name().toLowerCase());
        view.put("completion_mode", entity.getCompletionMode().name().toLowerCase());
        view.put("completion_timeout_seconds", entity.getCompletionTimeoutSeconds());
        view.put("poll_interval_seconds", entity.getPollIntervalSeconds());
        view.put("callback_token_configured", entity.getCallbackTokenHash() != null);
        view.put("callback_token_issued_at", entity.getCallbackTokenIssuedAt() == null
                ? null : entity.getCallbackTokenIssuedAt().toString());
        view.put("created_at", entity.getCreatedAt().toString());
        view.put("updated_at", entity.getUpdatedAt().toString());
        return view;
    }
}

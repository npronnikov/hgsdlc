package ru.hgd.sdlc.adapters.rest.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Управление конфигурациями внешних адаптеров (Settings → External Gates).
 * Секрет — write-only: в ответах только булев факт его наличия, никогда значение.
 */
@RestController
@RequestMapping("/api/teams/{teamId}/external-gates/adapters")
@RequiredArgsConstructor
public class ExternalGateAdapterController {

    private final ExternalAdapterConfigService configService;
    private final AuthorizationService authorizationService;

    public record CreateAdapterRequest(
            String id,
            String providerType,
            String displayName,
            String configYaml,
            String secretInput,
            Boolean activate
    ) {
    }

    public record UpdateAdapterRequest(
            String displayName,
            String configYaml,
            String secretInput,
            String status
    ) {
    }

    @GetMapping
    public List<Map<String, Object>> list(
            @org.springframework.web.bind.annotation.PathVariable UUID teamId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireTeamSettingsView(teamId, user);
        return configService.listByTeam(teamId).stream().map(ExternalGateAdapterController::toView).toList();
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID teamId, @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireTeamSettingsView(teamId, user);
        ExternalAdapterConfigEntity entity = configService.get(id);
        if (!entity.getTeamId().equals(teamId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return toView(entity);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@PathVariable UUID teamId,
            @RequestBody CreateAdapterRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireTeamSettingsEdit(teamId, user);
        ExternalAdapterConfigEntity entity = configService.create(new ExternalAdapterConfigService.CreateCommand(
                teamId,
                request.id(),
                request.providerType(),
                request.displayName(),
                request.configYaml(),
                request.secretInput(),
                Boolean.TRUE.equals(request.activate())));
        return ResponseEntity.status(HttpStatus201()).body(toView(entity));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable UUID teamId, @PathVariable String id,
            @RequestBody UpdateAdapterRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireTeamSettingsEdit(teamId, user);
        ExternalAdapterConfigEntity existing = configService.get(id);
        if (!existing.getTeamId().equals(teamId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return toView(configService.update(id, new ExternalAdapterConfigService.UpdateCommand(
                request.displayName(),
                request.configYaml(),
                request.secretInput(),
                parseStatus(request.status()))));
    }

    @PostMapping("/{id}/test-connection")
    public ExternalAdapterConfigService.TestConnectionResult testConnection(@PathVariable UUID teamId,
            @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireTeamSettingsView(teamId, user);
        ExternalAdapterConfigEntity existing = configService.get(id);
        if (!existing.getTeamId().equals(teamId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        return configService.testConnection(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID teamId, @PathVariable String id,
            @AuthenticationPrincipal User user) {
        authorizationService.requireTeamSettingsEdit(teamId, user);
        ExternalAdapterConfigEntity existing = configService.get(id);
        if (!existing.getTeamId().equals(teamId)) {
            throw new ru.hgd.sdlc.domain.shared.NotFoundException("Adapter not found: " + id);
        }
        configService.delete(id);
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

    /** Секрет в API никогда не возвращается — только факт наличия. */
    private static Map<String, Object> toView(ExternalAdapterConfigEntity entity) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", entity.getId());
        view.put("team_id", entity.getTeamId().toString());
        view.put("provider_type", entity.getProviderType());
        view.put("display_name", entity.getDisplayName());
        view.put("config_yaml", entity.getConfigYaml());
        view.put("config_sha256", entity.getConfigSha256());
        view.put("secret_configured", true);
        view.put("status", entity.getStatus().name().toLowerCase());
        view.put("created_at", entity.getCreatedAt().toString());
        view.put("updated_at", entity.getUpdatedAt().toString());
        return view;
    }
}

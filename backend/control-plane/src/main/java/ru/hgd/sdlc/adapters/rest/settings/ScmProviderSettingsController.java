package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
public class ScmProviderSettingsController {
    private final AuthorizationService authorizationService;
    private final ScmProviderConfigService scmProviderConfigService;

    public ScmProviderSettingsController(AuthorizationService authorizationService, ScmProviderConfigService scmProviderConfigService) {
        this.authorizationService = authorizationService;
        this.scmProviderConfigService = scmProviderConfigService;
    }

    @GetMapping("/scm-providers")
    public List<ScmProviderConfigResponse> listScmProviders(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return scmProviderConfigService.list().stream()
                .map(ScmProviderConfigResponse::from)
                .toList();
    }

    @PostMapping("/scm-providers")
    @ResponseStatus(HttpStatus.CREATED)
    public ScmProviderConfigResponse createScmProvider(
            @RequestBody ScmProviderConfigRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return ScmProviderConfigResponse.from(scmProviderConfigService.create(
                request.name(),
                request.scmProvider(),
                request.apiBaseUrl(),
                request.username(),
                request.apiToken()
        ));
    }

    @PatchMapping("/scm-providers/{id}")
    public ScmProviderConfigResponse updateScmProvider(
            @PathVariable UUID id,
            @RequestBody ScmProviderConfigRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return ScmProviderConfigResponse.from(scmProviderConfigService.update(
                id,
                request.name(),
                request.scmProvider(),
                request.apiBaseUrl(),
                request.username(),
                request.apiToken()
        ));
    }

    @DeleteMapping("/scm-providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteScmProvider(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        scmProviderConfigService.delete(id, user == null ? "system" : user.getUsername());
    }

    public record ScmProviderConfigRequest(
            @JsonProperty("name") String name,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("api_base_url") String apiBaseUrl,
            @JsonProperty("username") String username,
            @JsonProperty("api_token") String apiToken
    ) {}

    public record ScmProviderConfigResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("api_base_url") String apiBaseUrl,
            @JsonProperty("username") String username,
            @JsonProperty("token_masked") boolean tokenMasked,
            @JsonProperty("enabled") boolean enabled,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static ScmProviderConfigResponse from(ScmProviderConfigResult result) {
            return new ScmProviderConfigResponse(
                    result.id(),
                    result.name(),
                    result.scmProvider(),
                    result.apiBaseUrl(),
                    result.username(),
                    result.tokenMasked(),
                    result.enabled(),
                    result.createdAt(),
                    result.updatedAt(),
                    result.resourceVersion()
            );
        }
    }
}

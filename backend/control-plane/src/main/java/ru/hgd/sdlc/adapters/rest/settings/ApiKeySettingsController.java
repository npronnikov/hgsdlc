package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
public class ApiKeySettingsController {
    private final ApiKeyCommandUseCase apiKeyCommandUseCase;
    private final ApiKeyQueryUseCase apiKeyQueryUseCase;
    private final AuthorizationService authorizationService;
    private final ProjectQueries projectRepository;

    public ApiKeySettingsController(ApiKeyCommandUseCase apiKeyCommandUseCase, ApiKeyQueryUseCase apiKeyQueryUseCase,
            AuthorizationService authorizationService, ProjectQueries projectRepository) {
        this.apiKeyCommandUseCase = apiKeyCommandUseCase;
        this.apiKeyQueryUseCase = apiKeyQueryUseCase;
        this.authorizationService = authorizationService;
        this.projectRepository = projectRepository;
    }

    @GetMapping("/api-keys")
    public List<ApiKeyResponse> listApiKeys(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        List<ApiKeyEntity> keys = apiKeyQueryUseCase.listApiKeys();
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(keys);
        return keys.stream()
                .map((key) -> ApiKeyResponse.from(key, projectsById))
                .toList();
    }

    @PostMapping("/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiKeyCreateResponse createApiKey(
            @RequestBody ApiKeyCreateRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireUsersManage(user);
        if (request.name() == null || request.name().isBlank()) {
            throw new ValidationException("name is required");
        }
        if (request.expiresAt() == null) {
            throw new ValidationException("expires_at is required");
        }
        String actor = user == null ? "system" : user.getUsername();
        ApiKeyCommandUseCase.CreateApiKeyResult result = apiKeyCommandUseCase.createApiKey(
                request.name(), request.expiresAt(), validateProjects(request.allowedProjectIds()), actor,
                new ApiKeyActor(request.keyType(), request.actorUserId())
        );
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(result.key()));
        return new ApiKeyCreateResponse(ApiKeyResponse.from(result.key(), projectsById), result.plaintext());
    }

    /** Редактирование списка проектов ключа: тело — новый набор целиком. */
    @PutMapping("/api-keys/{id}/projects")
    public ApiKeyResponse updateApiKeyProjects(
            @PathVariable UUID id,
            @RequestBody ApiKeyProjectsRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireUsersManage(user);
        if (request == null || request.allowedProjectIds() == null || request.allowedProjectIds().isEmpty()) {
            throw new ValidationException("allowed_project_ids must contain at least one project id");
        }
        ApiKeyEntity updated = apiKeyCommandUseCase.updateApiKeyProjects(id, validateProjects(request.allowedProjectIds()));
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(updated));
        return ApiKeyResponse.from(updated, projectsById);
    }

    @PostMapping("/api-keys/{id}/revoke")
    public ApiKeyResponse revokeApiKey(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        authorizationService.requireUsersManage(user);
        ApiKeyEntity revoked = apiKeyCommandUseCase.revokeApiKey(id);
        Map<String, AllowedProjectResponse> projectsById = resolveAllowedProjects(List.of(revoked));
        return ApiKeyResponse.from(revoked, projectsById);
    }

    private Set<String> validateProjects(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new ValidationException("allowed_project_ids must contain at least one project id");
        }
        Set<UUID> ids = new java.util.LinkedHashSet<>();
        for (String value : requested) {
            UUID id = parseProjectId(value);
            if (id == null || !id.toString().equalsIgnoreCase(value) || !ids.add(id)) {
                throw new ValidationException("Expected a unique project UUID");
            }
        }
        if (projectRepository.findAllById(ids).size() != ids.size()) {
            throw new ValidationException("Unknown project");
        }
        return ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.toSet());
    }

    private Map<String, AllowedProjectResponse> resolveAllowedProjects(List<ApiKeyEntity> keys) {
        Set<UUID> projectIds = keys.stream()
                .flatMap((key) -> key.getAllowedProjectIds().stream())
                .map(this::parseProjectId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        Map<String, AllowedProjectResponse> projectsById = new LinkedHashMap<>();
        for (Project project : projectRepository.findAllById(projectIds)) {
            projectsById.put(project.getId().toString(), new AllowedProjectResponse(project.getId(), project.getName()));
        }
        return projectsById;
    }

    private UUID parseProjectId(String rawId) {
        try {
            return rawId == null || rawId.isBlank() ? null : UUID.fromString(rawId);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public record ApiKeyCreateRequest(
            @JsonProperty("key_type") ApiKeyActor.Type keyType,
            @JsonProperty("actor_user_id") UUID actorUserId,
            @JsonProperty("name") String name,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("allowed_project_ids") List<String> allowedProjectIds
    ) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new ValidationException("Unexpected API key field");
        }
    }

    public record ApiKeyProjectsRequest(
            @JsonProperty("allowed_project_ids") List<String> allowedProjectIds
    ) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new ValidationException("Unexpected API key field");
        }
    }

    public record ApiKeyCreateResponse(
            @JsonProperty("key") ApiKeyResponse key,
            @JsonProperty("api_key") String apiKey
    ) {}

    public record ApiKeyResponse(
            @JsonProperty("key_type") ApiKeyActor.Type keyType,
            @JsonProperty("actor_user_id") UUID actorUserId,
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("key_prefix") String keyPrefix,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("revoked_at") Instant revokedAt,
            @JsonProperty("last_used_at") Instant lastUsedAt,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("allowed_project_ids") Set<String> allowedProjectIds,
            @JsonProperty("allowed_projects") List<AllowedProjectResponse> allowedProjects
    ) {
        static ApiKeyResponse from(ApiKeyEntity key, Map<String, AllowedProjectResponse> projectsById) {
            return new ApiKeyResponse(
                    key.getKeyType(),
                    key.getActorUserId(),
                    key.getId(),
                    key.getName(),
                    key.getKeyPrefix(),
                    key.getExpiresAt(),
                    key.getRevokedAt(),
                    key.getLastUsedAt(),
                    key.getCreatedAt(),
                    key.getCreatedBy(),
                    key.getAllowedProjectIds(),
                    key.getAllowedProjectIds().stream()
                            .map(projectsById::get)
                            .filter(java.util.Objects::nonNull)
                            .toList()
            );
        }
    }

    public record AllowedProjectResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name
    ) {}
}

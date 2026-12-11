package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Именованные конфигурации запуска уровня проекта. Чтение — с правами просмотра
 * проекта (поиск в консоли, вкладка в настройках), запись и удаление — с правами
 * запуска из консоли. Ключ upsert — имя в теле запроса; отдельная конфигурация
 * читается и удаляется по id. Профиль содержит только идентификаторы, секретов нет.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/launch-profiles")
public class ProjectLaunchProfileController {

    private final ProjectLaunchProfileService service;

    public ProjectLaunchProfileController(ProjectLaunchProfileService service) {
        this.service = service;
    }

    public record UpsertRequest(
            String name,
            String flow_canonical_name,
            String flow_repository_alias,
            String publish_mode,
            String gate_mode,
            Map<String, String> external_gate_bindings,
            Long expected_resource_version
    ) {
    }

    public record ProductOwnerAccessRequest(
            Boolean shared_with_product_owner,
            String product_owner_repository_alias,
            Long expected_resource_version
    ) {
    }

    @GetMapping
    public List<Map<String, Object>> list(
            @PathVariable UUID projectId,
            @AuthenticationPrincipal User actor
    ) {
        return service.listByProject(projectId, actor).stream()
                .map(ProjectLaunchProfileController::toView)
                .toList();
    }

    @GetMapping("/{profileId}")
    public Map<String, Object> get(
            @PathVariable UUID projectId,
            @PathVariable UUID profileId,
            @AuthenticationPrincipal User actor
    ) {
        return toView(service.get(projectId, profileId, actor));
    }

    /** Имя — в теле, а не в пути: имена с пробелами/скобками не требуют экранирования. */
    @PutMapping
    public Map<String, Object> upsert(
            @PathVariable UUID projectId,
            @RequestBody UpsertRequest request,
            @AuthenticationPrincipal User actor
    ) {
        return toView(service.upsert(projectId, new ProjectLaunchProfileService.UpsertCommand(
                request.name(),
                request.flow_canonical_name(),
                request.flow_repository_alias(),
                request.publish_mode(),
                request.gate_mode(),
                request.external_gate_bindings(),
                request.expected_resource_version()), actor));
    }

    @DeleteMapping("/{profileId}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID projectId,
            @PathVariable UUID profileId,
            @AuthenticationPrincipal User actor
    ) {
        service.delete(projectId, profileId, actor);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{profileId}/product-owner-access")
    public Map<String, Object> setProductOwnerAccess(@PathVariable UUID projectId,
            @PathVariable UUID profileId, @RequestBody ProductOwnerAccessRequest request,
            @AuthenticationPrincipal User actor) {
        if (request == null || request.expected_resource_version() == null) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("expected_resource_version is required");
        }
        if (request.shared_with_product_owner() == null) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("shared_with_product_owner is required");
        }
        return toView(service.setProductOwnerAccess(projectId, profileId,
                request.shared_with_product_owner(), request.product_owner_repository_alias(),
                request.expected_resource_version(), actor));
    }

    public static Map<String, Object> toView(ProjectLaunchProfileService.ProfileView view) {
        // LinkedHashMap, а не Map.of: Map.entry запрещает null, а flow_repository_alias
        // легитимно отсутствует у конфигураций без артефакт-репозитория
        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("id", view.id().toString());
        response.put("project_id", view.projectId().toString());
        response.put("project_name", view.projectName());
        response.put("name", view.name());
        response.put("flow_canonical_name", view.flowCanonicalName());
        response.put("flow_repository_alias", view.flowRepositoryAlias());
        response.put("publish_mode", view.publishMode());
        response.put("gate_mode", view.gateMode());
        response.put("external_gate_bindings", view.externalGateBindings());
        response.put("flow_status", view.flowStatus());
        response.put("repository_alias_status", view.repositoryAliasStatus());
        response.put("bindings_health", view.bindingsHealth().stream()
                .map(binding -> Map.of(
                        "node_id", binding.nodeId(),
                        "adapter_id", binding.adapterId(),
                        "display_name", binding.displayName(),
                        "status", binding.status()))
                .toList());
        response.put("created_by", view.createdByUsername());
        response.put("created_at", view.createdAt().toString());
        response.put("updated_at", view.updatedAt().toString());
        response.put("resource_version", view.resourceVersion());
        response.put("shared_with_product_owner", view.sharedWithProductOwner());
        response.put("product_owner_repository_alias", view.productOwnerRepositoryAlias());
        return response;
    }
}

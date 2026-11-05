package ru.hgd.sdlc.application.project.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Именованные конфигурации запуска уровня проекта: сохраняются из консоли
 * запуска под именем, заданным пользователем, и применяются явным выбором из
 * поиска (автоподлива при выборе флоу нет). Значения применяются в форму как
 * выбранные пользователем; привязки адаптеров дополнительно проверяются
 * префлайтом при запуске.
 */
@Service
public class ProjectLaunchProfileService {

    private static final int MAX_BINDINGS = 20;
    private static final int MAX_NAME_CHARS = 128;
    private static final int MAX_SEARCH_RESULTS = 20;

    private final ProjectLaunchProfileRepository profiles;
    private final ProjectRepository projectRepository;
    private final WorkflowRepository workflowRepository;
    private final ProjectRepositoryRefRepository projectRepositoryRefs;
    private final ExternalAdapterConfigRepository adapterConfigs;
    private final AuthorizationService authorizationService;
    private final ObjectMapper mapper;
    private final ProductOwnerFlowEligibility productOwnerFlowEligibility;
    private final ExternalGateBindingService externalGateBindingService;

    public ProjectLaunchProfileService(
            ProjectLaunchProfileRepository profiles,
            ProjectRepository projectRepository,
            WorkflowRepository workflowRepository,
            ProjectRepositoryRefRepository projectRepositoryRefs,
            ExternalAdapterConfigRepository adapterConfigs,
            AuthorizationService authorizationService,
            ObjectMapper mapper,
            ProductOwnerFlowEligibility productOwnerFlowEligibility,
            ExternalGateBindingService externalGateBindingService
    ) {
        this.profiles = profiles;
        this.projectRepository = projectRepository;
        this.workflowRepository = workflowRepository;
        this.projectRepositoryRefs = projectRepositoryRefs;
        this.adapterConfigs = adapterConfigs;
        this.authorizationService = authorizationService;
        this.mapper = mapper;
        this.productOwnerFlowEligibility = productOwnerFlowEligibility;
        this.externalGateBindingService = externalGateBindingService;
    }

    public record UpsertCommand(
            String name,
            String flowCanonicalName,
            String flowRepositoryAlias,
            String publishMode,
            String gateMode,
            Map<String, String> externalGateBindings,
            Long expectedResourceVersion
    ) {
        public UpsertCommand withName(String nextName) {
            return new UpsertCommand(nextName, flowCanonicalName, flowRepositoryAlias, publishMode,
                    gateMode, externalGateBindings, expectedResourceVersion);
        }

        public UpsertCommand withFlowCanonicalName(String nextFlow) {
            return new UpsertCommand(name, nextFlow, flowRepositoryAlias, publishMode,
                    gateMode, externalGateBindings, expectedResourceVersion);
        }
    }

    /** Health одной привязки: адаптер существует, ACTIVE и принадлежит команде проекта. */
    public record BindingHealth(String nodeId, String adapterId, String displayName, String status) {
    }

    public record ProfileView(
            UUID id,
            UUID projectId,
            String projectName,
            String name,
            String flowCanonicalName,
            String flowRepositoryAlias,
            String publishMode,
            String gateMode,
            Map<String, String> externalGateBindings,
            String flowStatus,
            String repositoryAliasStatus,
            List<BindingHealth> bindingsHealth,
            String createdByUsername,
            Instant createdAt,
            Instant updatedAt,
            long resourceVersion,
            boolean sharedWithProductOwner,
            String productOwnerRepositoryAlias
    ) {
    }

    public record ProductOwnerRunValues(String flowCanonicalName, String flowRepositoryAlias,
            String repositoryAlias, String publishMode, String gateMode,
            Map<String, String> externalGateBindings) {
    }

    /** Чтение — всем, кто видит проект (поиск в консоли, вкладка в настройках). */
    public ProfileView get(UUID projectId, UUID profileId, User actor) {
        authorizationService.requireProjectView(projectId, actor);
        ProjectLaunchProfileEntity profile = requireProfile(projectId, profileId);
        if (productOwnerOnly(actor) && !profile.isSharedWithProductOwner()) {
            throw new NotFoundException("Launch profile not found: " + profileId);
        }
        return toView(requireProject(projectId), profile);
    }

    public List<ProfileView> listByProject(UUID projectId, User actor) {
        authorizationService.requireProjectView(projectId, actor);
        Project project = requireProject(projectId);
        ViewLookupCache cache = new ViewLookupCache();
        return profiles.findByProjectIdOrderByNameAsc(projectId).stream()
                .filter(profile -> !productOwnerOnly(actor) || profile.isSharedWithProductOwner())
                .map(profile -> toView(project, profile, cache))
                .toList();
    }

    /** Все доступные конфигурации для списка, открываемого без фильтра. */
    public List<ProfileView> listAccessible(User actor) {
        return findAccessibleProfiles("", actor, Long.MAX_VALUE);
    }

    /**
     * Поиск конфигураций по имени, проекту или флоу по всем проектам, доступным
     * актёру. Лист несёт всё для применения в форму (ленивых догрузок нет:
     * тяжёлых данных в конфигурации больше нет), поэтому ограничен 20 строками.
     */
    public List<ProfileView> search(String query, User actor) {
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty() || q.length() > 100) {
            return List.of();
        }
        return findAccessibleProfiles(q, actor, MAX_SEARCH_RESULTS);
    }

    private List<ProfileView> findAccessibleProfiles(String query, User actor, long limit) {
        List<Project> accessible = authorizationService.listAccessibleProjects(actor);
        if (accessible.isEmpty()) {
            return List.of();
        }
        java.util.Map<UUID, Project> byId = new java.util.HashMap<>();
        for (Project project : accessible) {
            byId.put(project.getId(), project);
        }
        ViewLookupCache cache = new ViewLookupCache();
        return profiles.findByProjectIdIn(new ArrayList<>(byId.keySet())).stream()
                // страховка от чужих строк: только проекты, доступные актёру
                .filter(profile -> byId.containsKey(profile.getProjectId()))
                .filter(profile -> !productOwnerOnly(actor) || profile.isSharedWithProductOwner())
                .filter(profile -> query.isEmpty() || matches(profile, byId.get(profile.getProjectId()), query))
                .sorted(java.util.Comparator.comparing(ProjectLaunchProfileEntity::getUpdatedAt).reversed())
                .limit(limit)
                .map(profile -> toView(byId.get(profile.getProjectId()), profile, cache))
                .toList();
    }

    private static boolean matches(ProjectLaunchProfileEntity profile, Project project, String q) {
        return containsIgnoreCase(profile.getName(), q)
                || containsIgnoreCase(profile.getFlowCanonicalName(), q)
                || (project != null && containsIgnoreCase(project.getName(), q));
    }

    private static boolean containsIgnoreCase(String value, String q) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains(q);
    }

    public ProfileView upsert(UUID projectId, UpsertCommand command, User actor) {
        if (actor == null || actor.getId() == null || actor.getUsername() == null || actor.getUsername().isBlank()) {
            throw new ValidationException("Actor identity is required");
        }
        Project project = authorizationService.requireLaunchFromRunConsole(projectId, actor);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ValidationException("Project is archived and cannot be launched: " + projectId);
        }
        String name = requireName(command == null ? null : command.name());
        String flow = requireFlowName(command == null ? null : command.flowCanonicalName());
        requireLaunchableFlow(flow);
        RunPublishMode publishMode = parsePublishMode(command);
        RunGateMode gateMode = parseGateMode(command);
        Map<String, String> bindings = validatedBindings(project, command.externalGateBindings());
        String repositoryAlias = validatedRepositoryAlias(project, command.flowRepositoryAlias());

        ProjectLaunchProfileEntity existing = profiles.findByProjectIdAndName(projectId, name).orElse(null);
        if (existing == null) {
            if (command.expectedResourceVersion() != null) {
                throw new ConflictException("Launch profile does not exist yet: expected_resource_version must be null");
            }
            ProjectLaunchProfileEntity created;
            try {
                created = profiles.save(ProjectLaunchProfileEntity.builder()
                    .id(UUID.randomUUID())
                    .projectId(projectId)
                    .name(name)
                    .flowCanonicalName(flow)
                    .flowRepositoryAlias(repositoryAlias)
                    .publishMode(publishMode.apiValue())
                    .gateMode(gateMode.name().toLowerCase(java.util.Locale.ROOT))
                    .externalGateBindingsJson(toBindingsJson(bindings))
                    .createdByUserId(actor.getId())
                    .createdByUsername(actor.getUsername())
                    .createdAt(Instant.now())
                    .updatedAt(Instant.now())
                    .build());
            } catch (DataIntegrityViolationException race) {
                // P02: только известное ограничение uq_project_launch_profile
                // (конкурентный первый upsert с тем же именем) — конфликт версий;
                // неизвестные integrity-сбои не маскируются и пробрасываются как 5xx.
                Throwable root = race.getMostSpecificCause();
                String detail = root.getMessage() == null
                        ? ""
                        : root.getMessage().toLowerCase(java.util.Locale.ROOT);
                if (detail.contains("uq_project_launch_profile")) {
                    throw new ConflictException("Launch profile was created concurrently: reload and retry");
                }
                throw race;
            }
            return toView(project, created);
        }
        if (command.expectedResourceVersion() == null
                || existing.getResourceVersion() != command.expectedResourceVersion()) {
            throw new ConflictException("Launch profile changed: reload and retry (resource_version mismatch)");
        }
        existing.setFlowCanonicalName(flow);
        existing.setFlowRepositoryAlias(repositoryAlias);
        existing.setPublishMode(publishMode.apiValue());
        existing.setGateMode(gateMode.name().toLowerCase(java.util.Locale.ROOT));
        existing.setExternalGateBindingsJson(toBindingsJson(bindings));
        existing.setSharedWithProductOwner(false);
        existing.setProductOwnerRepositoryAlias(null);
        existing.setUpdatedAt(Instant.now());
        try {
            return toView(project, profiles.save(existing));
        } catch (org.springframework.dao.OptimisticLockingFailureException lost) {
            // конкурентный upsert успел закоммитить ту же версию: CAS-проверка выше
            // прошла у обоих, проигравший узнаёт об этом только на flush
            throw new ConflictException("Launch profile changed: reload and retry (resource_version mismatch)");
        }
    }

    public void delete(UUID projectId, UUID profileId, User actor) {
        authorizationService.requireLaunchFromRunConsole(projectId, actor);
        requireProject(projectId);
        ProjectLaunchProfileEntity profile = requireProfile(projectId, profileId);
        profiles.deleteById(profile.getId());
    }

    public ProfileView setProductOwnerAccess(UUID projectId, UUID profileId, boolean shared,
            String repositoryAlias, long expectedResourceVersion, User actor) {
        Project project = authorizationService.requireLaunchFromRunConsole(projectId, actor);
        ProjectLaunchProfileEntity profile = requireProfile(projectId, profileId);
        if (profile.getResourceVersion() != expectedResourceVersion) {
            throw new ConflictException("Launch profile changed: reload and retry (resource_version mismatch)");
        }
        if (shared) {
            if (project.getStatus() != ProjectStatus.ACTIVE) {
                throw new ValidationException("Project is archived and cannot be launched: " + projectId);
            }
            var flowModel = productOwnerFlowEligibility.requireLaunchable(profile.getFlowCanonicalName());
            String selectedAlias = validatedRepositoryAlias(project, repositoryAlias);
            if (selectedAlias == null) {
                throw new ValidationException("product_owner_repository_alias is required");
            }
            if (profile.getFlowRepositoryAlias() != null
                    && !profile.getFlowRepositoryAlias().equals(selectedAlias)) {
                throw new ValidationException("product_owner_repository_alias must match flow_repository_alias");
            }
            Map<String, String> bindings = validatedBindings(project, requiredBindings(profile));
            externalGateBindingService.validateBindingPossible(projectId, flowModel, bindings);
            profile.setProductOwnerRepositoryAlias(selectedAlias);
        } else {
            profile.setProductOwnerRepositoryAlias(null);
        }
        profile.setSharedWithProductOwner(shared);
        profile.setUpdatedAt(Instant.now());
        try {
            return toView(project, profiles.save(profile));
        } catch (org.springframework.dao.OptimisticLockingFailureException lost) {
            throw new ConflictException("Launch profile changed: reload and retry (resource_version mismatch)");
        }
    }

    public ProductOwnerRunValues prepareProductOwnerRun(UUID projectId, UUID profileId,
            long expectedResourceVersion, User actor) {
        Project project = authorizationService.requireLaunchFromProductUi(projectId, actor);
        ProjectLaunchProfileEntity profile = requireProfile(projectId, profileId);
        if (!profile.isSharedWithProductOwner()) {
            throw new NotFoundException("Launch profile not found: " + profileId);
        }
        if (profile.getResourceVersion() != expectedResourceVersion) {
            throw new ConflictException("Launch profile changed: reload and retry (resource_version mismatch)");
        }
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ValidationException("Project is archived and cannot be launched: " + projectId);
        }
        var flowModel = productOwnerFlowEligibility.requireLaunchable(profile.getFlowCanonicalName());
        String repositoryAlias = validatedRepositoryAlias(project, profile.getProductOwnerRepositoryAlias());
        if (repositoryAlias == null) {
            throw new ValidationException("product_owner_repository_alias is required");
        }
        if (profile.getFlowRepositoryAlias() != null
                && !profile.getFlowRepositoryAlias().equals(repositoryAlias)) {
            throw new ValidationException("product_owner_repository_alias must match flow_repository_alias");
        }
        Map<String, String> bindings = validatedBindings(project, requiredBindings(profile));
        externalGateBindingService.validateBindingPossible(projectId, flowModel, bindings);
        return new ProductOwnerRunValues(profile.getFlowCanonicalName(), profile.getFlowRepositoryAlias(),
                repositoryAlias, profile.getPublishMode(), profile.getGateMode(), bindings);
    }

    private Map<String, String> requiredBindings(ProjectLaunchProfileEntity profile) {
        String json = profile.getExternalGateBindingsJson();
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {});
        } catch (Exception ex) {
            throw new ValidationException("Invalid stored external_gate_bindings");
        }
    }

    private boolean productOwnerOnly(User actor) {
        return actor != null && actor.hasTeamRole(TeamRole.PRODUCT_OWNER)
                && !authorizationService.isPlatformOperator(actor);
    }

    /** Имя — ключ конфигурации в рамках проекта: без дефолтов, 1..128, одной строкой. */
    private static String requireName(String raw) {
        if (raw == null) {
            throw new ValidationException("name is required (max " + MAX_NAME_CHARS + " chars)");
        }
        String name = raw.trim();
        if (name.isEmpty() || name.length() > MAX_NAME_CHARS) {
            throw new ValidationException("name is required (max " + MAX_NAME_CHARS + " chars)");
        }
        if (name.matches(".*[\\r\\n\\t].*")) {
            throw new ValidationException("name must be a single line without control characters");
        }
        return name;
    }

    private Project requireProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private ProjectLaunchProfileEntity requireProfile(UUID projectId, UUID profileId) {
        return profiles.findByIdAndProjectId(profileId, projectId)
                .orElseThrow(() -> new NotFoundException("Launch profile not found: " + profileId));
    }

    private static String requireFlowName(String flowCanonicalName) {
        if (flowCanonicalName == null || flowCanonicalName.isBlank() || flowCanonicalName.length() > 194) {
            throw new ValidationException("flow_canonical_name is required (max 194 chars)");
        }
        return flowCanonicalName.trim();
    }

    /** Конфигурация имеет смысл только для реального запускаемого флоу: опечатки
     *  по canonical name не должны оседать мёртвыми строками в настройках. */
    private void requireLaunchableFlow(String flowCanonicalName) {
        var flowVersion = workflowRepository.findFirstByCanonicalName(flowCanonicalName)
                .orElseThrow(() -> new ValidationException("Flow not found: " + flowCanonicalName));
        if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
            throw new ValidationException("Flow is not published: " + flowCanonicalName);
        }
        if (flowVersion.getLifecycleStatus() != null
                && flowVersion.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is not active: " + flowCanonicalName);
        }
    }

    private static RunPublishMode parsePublishMode(UpsertCommand command) {
        try {
            return RunPublishMode.fromApiValue(command == null ? null : command.publishMode());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    private static RunGateMode parseGateMode(UpsertCommand command) {
        try {
            return RunGateMode.fromApiValue(command == null ? null : command.gateMode());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    /**
     * Привязки проверяются жёстко при сохранении: конфигурация адаптера должна
     * существовать, быть ACTIVE и принадлежать команде проекта. Соответствие
     * нодам флоу проверит префлайт при следующем запуске.
     */
    private Map<String, String> validatedBindings(Project project, Map<String, String> raw) {
        Map<String, String> bindings = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return bindings;
        }
        if (raw.size() > MAX_BINDINGS) {
            throw new ValidationException("external_gate_bindings must contain at most " + MAX_BINDINGS + " entries");
        }
        raw.forEach((nodeId, adapterId) -> {
            if (nodeId == null || nodeId.isBlank() || nodeId.length() > 160
                    || adapterId == null || adapterId.isBlank()) {
                throw new ValidationException("external_gate_bindings keys (node id, max 160 chars) and values are required");
            }
            ExternalAdapterConfigEntity adapter = adapterConfigs.findById(adapterId.trim().toLowerCase(java.util.Locale.ROOT))
                    .orElseThrow(() -> new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: '"
                            + adapterId + "' does not exist (node '" + nodeId + "')"));
            if (!project.getId().equals(adapter.getProjectId())) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' belongs to another team (node '" + nodeId + "')");
            }
            if (adapter.getStatus() != ExternalAdapterStatus.ACTIVE) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' is not ACTIVE");
            }
            bindings.put(nodeId.trim(), adapter.getId());
        });
        return bindings;
    }


    private String validatedRepositoryAlias(Project project, String alias) {
        if (alias == null || alias.isBlank()) {
            return null;
        }
        String trimmed = alias.trim();
        boolean exists = projectRepositoryRefs.findByProjectIdOrderByAliasAsc(project.getId()).stream()
                .anyMatch(ref -> trimmed.equals(ref.getAlias()));
        if (!exists) {
            throw new ValidationException("flow_repository_alias does not belong to project: " + trimmed);
        }
        return trimmed;
    }

    private ProfileView toView(Project project, ProjectLaunchProfileEntity profile) {
        return toView(project, profile, new ViewLookupCache());
    }

    /** Кеш принадлежит одному ответу, а не singleton-сервису или пользователю. */
    private static final class ViewLookupCache {
        private final Map<String, String> flowStatuses = new HashMap<>();
        private final Map<UUID, Set<String>> repositoryAliases = new HashMap<>();
        private final Map<String, Optional<ExternalAdapterConfigEntity>> adapters = new HashMap<>();
    }

    private ProfileView toView(Project project, ProjectLaunchProfileEntity profile, ViewLookupCache cache) {
        Map<String, String> bindings = fromBindingsJson(profile.getExternalGateBindingsJson());
        List<BindingHealth> health = new ArrayList<>();
        bindings.forEach((nodeId, adapterId) -> {
            ExternalAdapterConfigEntity adapter = cache.adapters
                    .computeIfAbsent(adapterId, adapterConfigs::findById).orElse(null);
            health.add(new BindingHealth(nodeId, adapterId,
                    adapter == null ? adapterId : adapter.getDisplayName(), adapterHealth(project, adapter)));
        });
        String repositoryAliasStatus = profile.getFlowRepositoryAlias() == null ? "unset"
                : cache.repositoryAliases.computeIfAbsent(profile.getProjectId(), id ->
                        projectRepositoryRefs.findByProjectIdOrderByAliasAsc(id).stream()
                                .map(ref -> ref.getAlias()).collect(java.util.stream.Collectors.toSet()))
                        .contains(profile.getFlowRepositoryAlias()) ? "ok" : "missing";
        return new ProfileView(
                profile.getId(),
                profile.getProjectId(),
                project == null ? null : project.getName(),
                profile.getName(),
                profile.getFlowCanonicalName(),
                profile.getFlowRepositoryAlias(),
                profile.getPublishMode(),
                profile.getGateMode(),
                bindings,
                cache.flowStatuses.computeIfAbsent(profile.getFlowCanonicalName(), this::flowStatus),
                repositoryAliasStatus,
                List.copyOf(health),
                profile.getCreatedByUsername(),
                profile.getCreatedAt(),
                profile.getUpdatedAt(),
                profile.getResourceVersion(),
                profile.isSharedWithProductOwner(),
                profile.getProductOwnerRepositoryAlias());
    }

    /** Флоу мог быть удалён или снят с публикации после сохранения конфигурации:
     *  настройки показывают это честно, а не молча. */
    private String flowStatus(String flowCanonicalName) {
        var flowVersion = workflowRepository.findFirstByCanonicalName(flowCanonicalName).orElse(null);
        if (flowVersion == null) {
            return "missing";
        }
        if (flowVersion.getStatus() != FlowStatus.PUBLISHED) {
            return "unpublished";
        }
        if (flowVersion.getLifecycleStatus() != null
                && flowVersion.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            return "retired";
        }
        return "ok";
    }

    private String adapterHealth(Project project, ExternalAdapterConfigEntity adapter) {
        if (adapter == null || !project.getId().equals(adapter.getProjectId())) {
            return "missing";
        }
        return adapter.getStatus() == ExternalAdapterStatus.ACTIVE ? "ok" : "disabled";
    }

    private String toBindingsJson(Map<String, String> bindings) {
        if (bindings == null || bindings.isEmpty()) {
            return null;
        }
        try {
            return mapper.writeValueAsString(bindings);
        } catch (Exception ex) {
            throw new ValidationException("Failed to serialize external_gate_bindings");
        }
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new ValidationException("Failed to serialize launch profile payload");
        }
    }


    private Map<String, String> fromBindingsJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }
}

package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Поля сущности, по которым журнал действий показывает «было — стало». В проекцию попадают
 * идентификаторы и параметры настройки, а не содержимое: у правил проекта — только размер,
 * у вебхука — факт наличия токена, у сервера MCP — конфигурация, в которой секреты уже
 * заменены ссылками; у провайдера хранилища исходников и ключа API — параметры без секрета.
 * Значения проходят общую маскировку деталей при записи события.
 */
@Component
public class ActivityEntityProjection {

    private static final TypeReference<LinkedHashMap<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };

    private final ProjectRepository projects;
    private final ProjectLaunchProfileRepository launchProfiles;
    private final McpServerSettingsRepository mcpServers;
    private final WebhookRepository webhooks;
    private final TeamRepository teams;
    private final ExecutionRunScheduleRepository schedules;
    private final ProjectRepositoryRefRepository projectRepositories;
    private final ProjectPublicationTemplatesRepository publicationTemplates;
    private final ScmProviderConfigRepository scmProviders;
    private final ApiKeyRepository apiKeys;
    private final ObjectMapper objectMapper;

    public ActivityEntityProjection(ProjectRepository projects,
                                    ProjectLaunchProfileRepository launchProfiles,
                                    McpServerSettingsRepository mcpServers,
                                    WebhookRepository webhooks,
                                    TeamRepository teams,
                                    ExecutionRunScheduleRepository schedules,
                                    ProjectRepositoryRefRepository projectRepositories,
                                    ProjectPublicationTemplatesRepository publicationTemplates,
                                    ScmProviderConfigRepository scmProviders,
                                    ApiKeyRepository apiKeys,
                                    ObjectMapper objectMapper) {
        this.projects = projects;
        this.launchProfiles = launchProfiles;
        this.mcpServers = mcpServers;
        this.webhooks = webhooks;
        this.teams = teams;
        this.schedules = schedules;
        this.projectRepositories = projectRepositories;
        this.publicationTemplates = publicationTemplates;
        this.scmProviders = scmProviders;
        this.apiKeys = apiKeys;
        this.objectMapper = objectMapper;
    }

    /** Идентификатор профиля запуска по проекту и имени либо null, если профиля с таким именем нет. */
    public String launchProfileId(UUID projectId, String name) {
        return launchProfiles.findByProjectIdAndName(projectId, name)
                .map(profile -> profile.getId().toString()).orElse(null);
    }

    /** Есть ли у типа проекция: если нет, запрос не читает лишнего из базы. */
    public boolean tracked(String entityType) {
        return entityType != null && switch (entityType) {
            case "project", "launch_profile", "mcp_server", "outbound_webhook", "team", "run_schedule",
                 "scm_provider", "api_key" -> true;
            default -> false;
        };
    }

    /** Состояние сущности сейчас; пусто, если сущность удалена или тип не отслеживается. */
    public Optional<Map<String, Object>> read(String entityType, UUID id, UUID projectId) {
        if (!tracked(entityType) || id == null) {
            return Optional.empty();
        }
        return switch (entityType) {
            case "project" -> projects.findById(id).map(this::ofProject);
            case "launch_profile" -> launchProfiles.findByIdAndProjectId(id, projectId).map(this::ofLaunchProfile);
            case "mcp_server" -> mcpServers.findById(id).map(this::ofMcpServer);
            case "outbound_webhook" -> webhooks.findOutboundHookById(id).map(this::ofWebhook);
            case "team" -> teams.findById(id).map(this::ofTeam);
            case "scm_provider" -> scmProviders.findById(id).map(this::ofScmProvider);
            case "api_key" -> apiKeys.findById(id).map(this::ofApiKey);
            default -> schedules.findById(id).map(this::ofSchedule);
        };
    }

    private Map<String, Object> ofProject(Project project) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", project.getName());
        state.put("description", project.getDescription());
        state.put("team_id", project.getTeamId());
        state.put("scm_provider_id", project.getScmProviderId());
        state.put("status", String.valueOf(project.getStatus()));
        state.put("gate_commit_identity_mode", String.valueOf(project.getGateCommitIdentityMode()));
        state.put("outbound_webhooks_enabled", project.isOutboundWebhooksEnabled());
        String rules = project.getRulesBootstrapMarkdown();
        state.put("rules_bootstrap_markdown_chars", rules == null ? 0 : rules.length());
        // адрес и ветка — скалярами: вложенный объект в разнице полей обрезается маскировкой
        for (ProjectRepositoryEntity repository
                : projectRepositories.findByProjectIdOrderByAliasAsc(project.getId())) {
            state.put("repository_url." + repository.getAlias(), repository.getRepoUrl());
            state.put("repository_branch." + repository.getAlias(), repository.getDefaultBranch());
        }
        publicationTemplates.findByProjectId(project.getId()).ifPresent(templates -> {
            putTemplateChars(state, "publish_commit_message", templates.getPublishCommitMessage());
            putTemplateChars(state, "publish_pr_title", templates.getPublishPrTitle());
            putTemplateChars(state, "publish_pr_body", templates.getPublishPrBody());
            putTemplateChars(state, "human_approval_commit_message", templates.getHumanApprovalCommitMessage());
            putTemplateChars(state, "takeover_snapshot_commit_message", templates.getTakeoverSnapshotCommitMessage());
            putTemplateChars(state, "failure_snapshot_commit_message", templates.getFailureSnapshotCommitMessage());
        });
        return state;
    }

    private static void putTemplateChars(Map<String, Object> state, String name, String template) {
        state.put("publication_template." + name + "_chars", template == null ? null : template.length());
    }

    private Map<String, Object> ofLaunchProfile(ProjectLaunchProfileEntity profile) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", profile.getName());
        state.put("flow_canonical_name", profile.getFlowCanonicalName());
        state.put("flow_repository_alias", profile.getFlowRepositoryAlias());
        state.put("publish_mode", profile.getPublishMode());
        state.put("gate_mode", profile.getGateMode());
        state.put("external_gate_bindings", bindings(profile.getExternalGateBindingsJson()));
        state.put("shared_with_product_owner", profile.isSharedWithProductOwner());
        state.put("product_owner_repository_alias", profile.getProductOwnerRepositoryAlias());
        return state;
    }

    private Map<String, Object> ofMcpServer(McpServerSettingEntity server) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("canonical_name", server.getCanonicalName());
        state.put("description", server.getDescription());
        state.put("enabled", server.isEnabled());
        state.put("transport", String.valueOf(server.getTransport()));
        for (Map.Entry<String, Object> entry : jsonObject(server.getConfigJson()).entrySet()) {
            state.put("config." + entry.getKey(), entry.getValue());
        }
        return state;
    }

    private Map<String, Object> ofWebhook(OutboundHookEntity hook) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", hook.getName());
        state.put("display_name", hook.getDisplayName());
        state.put("url", hook.getUrl());
        state.put("method", hook.getMethod());
        state.put("event", String.valueOf(hook.getEvent()));
        state.put("header_name", hook.getHeaderName());
        // значение токена журнал не хранит — только факт, что он задан
        state.put("token_set", hook.getToken() != null && !hook.getToken().isBlank());
        return state;
    }

    private Map<String, Object> ofTeam(Team team) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", team.getName());
        state.put("status", String.valueOf(team.getStatus()));
        state.put("default_team", team.isDefaultTeam());
        return state;
    }

    /** Значение ключа доступа журнал не хранит — только факт, что оно задано. */
    private Map<String, Object> ofScmProvider(ScmProviderConfig provider) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", provider.getName());
        state.put("scm_provider", provider.getScmProvider());
        state.put("api_base_url", provider.getApiBaseUrl());
        state.put("username", provider.getUsername());
        state.put("key_set", provider.getApiToken() != null && !provider.getApiToken().isBlank());
        return state;
    }

    private Map<String, Object> ofApiKey(ApiKeyEntity apiKey) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", apiKey.getName());
        state.put("expires_at", String.valueOf(apiKey.getExpiresAt()));
        state.put("revoked", apiKey.getRevokedAt() != null);
        state.put("allowed_projects", apiKey.getAllowedProjectIds().size());
        state.put("created_by", apiKey.getCreatedBy());
        return state;
    }

    private Map<String, Object> ofSchedule(RunScheduleEntity schedule) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("flow_canonical_name", schedule.getFlowCanonicalName());
        state.put("target_branch", schedule.getTargetBranch());
        state.put("flow_repository_alias", schedule.getFlowRepositoryAlias());
        state.put("ai_session_mode", String.valueOf(schedule.getAiSessionMode()));
        state.put("publish_mode", String.valueOf(schedule.getPublishMode()));
        state.put("gate_mode", String.valueOf(schedule.getGateMode()));
        state.put("debug_mode", schedule.isDebugMode());
        state.put("cron_expr", schedule.getCronExpr());
        state.put("timezone", schedule.getTimezone());
        state.put("overlap_strategy", String.valueOf(schedule.getOverlapStrategy()));
        state.put("status", String.valueOf(schedule.getStatus()));
        state.put("project_id", schedule.getProjectId());
        return state;
    }

    /** Привязки внешних гейтов — только имена: какие гейты настроены, без адресов и токенов. */
    private Object bindings(String json) {
        return jsonObject(json).keySet().stream().sorted().toList();
    }

    private Map<String, Object> jsonObject(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, JSON_OBJECT);
        } catch (JsonProcessingException unreadable) {
            return new LinkedHashMap<>();
        }
    }
}

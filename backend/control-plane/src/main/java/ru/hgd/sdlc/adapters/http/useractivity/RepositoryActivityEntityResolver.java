package ru.hgd.sdlc.adapters.http.useractivity;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.util.Optional;
import java.util.UUID;

/**
 * Название и проект сущности для события журнала. Событие переживает удаление сущности, а
 * читатель журнала не должен идти за названием в справочник: название снимается в момент события.
 * Ошибка или отсутствие сущности не мешает записи — тогда в событии остаётся идентификатор.
 */
@Component
public class RepositoryActivityEntityResolver implements ActivityEntityResolver {

    /** {@code title} — название в бизнес-терминах; {@code projectId} — проект, к которому относится сущность. */

    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionGateInstanceRepository gates;
    private final ProjectRepository projects;
    private final ScmProviderConfigRepository scmProviders;
    private final ApiKeyRepository apiKeys;
    private final TeamRepository teams;
    private final ProjectLaunchProfileRepository launchProfiles;
    private final McpServerSettingsRepository mcpServers;
    private final WebhookRepository webhooks;

    public RepositoryActivityEntityResolver(ExecutionRunRepository runs,
                                 ExecutionRunScheduleRepository schedules,
                                 ExecutionGateInstanceRepository gates,
                                 ProjectRepository projects,
                                 ScmProviderConfigRepository scmProviders,
                                 ApiKeyRepository apiKeys,
                                 TeamRepository teams,
                                 ProjectLaunchProfileRepository launchProfiles,
                                 McpServerSettingsRepository mcpServers,
                                 WebhookRepository webhooks) {
        this.runs = runs;
        this.schedules = schedules;
        this.gates = gates;
        this.projects = projects;
        this.scmProviders = scmProviders;
        this.apiKeys = apiKeys;
        this.teams = teams;
        this.launchProfiles = launchProfiles;
        this.mcpServers = mcpServers;
        this.webhooks = webhooks;
    }


    @Override
    public Optional<Reference> resolve(String entityType, String entityId) {
        return resolve(entityType, entityId, null);
    }

    /** {@code projectId} — проект из пути запроса: профиль запуска ищется внутри своего проекта. */

    @Override
    public Optional<Reference> resolve(String entityType, String entityId, UUID projectId) {
        if (entityType == null || entityId == null || entityId.isBlank()) {
            return Optional.empty();
        }
        UUID id = parse(entityId);
        if (id == null) {
            return Optional.empty();
        }
        return switch (entityType) {
            case "run" -> runs.findById(id).map(this::ofRun);
            case "run_schedule" -> schedules.findById(id).map(schedule -> new Reference(
                    schedule.getFlowCanonicalName(), schedule.getProjectId()));
            case "gate" -> gates.findRunIdByGateId(id).flatMap(runs::findById).map(this::ofRun);
            case "project" -> projects.findById(id).map(project -> new Reference(project.getName(), id));
            case "scm_provider" -> scmProviders.findById(id).map(provider -> new Reference(provider.getName(), null));
            case "api_key" -> apiKeys.findById(id).map(apiKey -> new Reference(apiKey.getName(), null));
            case "team" -> teams.findById(id).map(team -> new Reference(team.getName(), null));
            case "launch_profile" -> projectId == null ? Optional.empty()
                    : launchProfiles.findByIdAndProjectId(id, projectId)
                            .map(profile -> new Reference(profile.getName(), projectId));
            case "mcp_server" -> mcpServers.findById(id)
                    .map(server -> new Reference(server.getCanonicalName(), server.getProjectId()));
            case "outbound_webhook" -> webhooks.findOutboundHookById(id)
                    .map(hook -> new Reference(hook.getDisplayName() == null ? hook.getName() : hook.getDisplayName(),
                            hook.getProjectId()));
            default -> Optional.empty();
        };
    }

    private Reference ofRun(RunEntity run) {
        return new Reference(run.getFlowCanonicalName(), run.getProjectId());
    }

    private static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}

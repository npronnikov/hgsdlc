package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class RunScheduleRestMapper {
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    public RunScheduleRestMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public CreateRunScheduleCommand toCreateCommand(RunScheduleController.RunScheduleCreateRequest request) {
        return new CreateRunScheduleCommand(
                request.projectId(),
                request.targetBranch(),
                request.flowCanonicalName(),
                request.featureRequest(),
                request.aiSessionMode(),
                request.publishMode(),
                request.gateMode(),
                request.workBranch(),
                request.env(),
                request.outboundHooks() == null ? java.util.List.of() : request.outboundHooks().stream()
                        .map(hook -> new ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                request.cronExpr(),
                request.timezone(),
                request.overlapStrategy(),
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides(),
                request.externalGateBindings()
        );
    }

    public RunScheduleController.RunScheduleResponse toResponse(ScheduleView schedule) {
        return new RunScheduleController.RunScheduleResponse(
                schedule.id(),
                schedule.projectId(),
                schedule.flowCanonicalName(),
                schedule.targetBranch(),
                schedule.featureRequest(),
                schedule.aiSessionMode() == null ? null : schedule.aiSessionMode().apiValue(),
                schedule.publishMode() == null ? null : schedule.publishMode().name().toLowerCase(Locale.ROOT),
                schedule.gateMode() == null ? null : schedule.gateMode().name().toLowerCase(Locale.ROOT),
                schedule.workBranch(),
                schedule.envJson(),
                parseOutboundHooks(schedule.outboundHooksJson()),
                schedule.debugMode(),
                schedule.cronExpr(),
                schedule.timezone(),
                schedule.overlapStrategy() == null ? null : schedule.overlapStrategy().apiValue(),
                schedule.status() == null ? null : schedule.status().apiValue(),
                schedule.queueOnePending(),
                schedule.lastRunId(),
                schedule.lastRunStatus(),
                schedule.lastFireAt(),
                schedule.nextFireAt(),
                schedule.createdAt(),
                schedule.updatedAt(),
                schedule.resourceVersion(),
                parseStringList(schedule.repositoryAliasesJson()),
                parseStringMap(schedule.repositoryAliasMappingJson()),
                schedule.flowRepositoryAlias(),
                parseStringMap(schedule.repositoryBranchOverridesJson()),
                parseStringMap(schedule.externalGateBindingsJson()),
                schedule.lastLaunchErrorCode(),
                schedule.lastLaunchErrorMessage()
        );
    }

    private List<String> parseStringList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, String> parseStringMap(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_MAP_TYPE);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private java.util.List<RunCreationController.RunOutboundHookRequest> parseOutboundHooks(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return java.util.List.of();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(rawJson);
            if (!node.isArray()) {
                return java.util.List.of();
            }
            java.util.List<RunCreationController.RunOutboundHookRequest> result = new java.util.ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode item : node) {
                String hookId = item.path("hook_id").asText(null);
                if (hookId != null && !hookId.isBlank()) {
                    result.add(new RunCreationController.RunOutboundHookRequest(java.util.UUID.fromString(hookId)));
                }
            }
            return result;
        } catch (Exception ex) {
            return java.util.List.of();
        }
    }
}

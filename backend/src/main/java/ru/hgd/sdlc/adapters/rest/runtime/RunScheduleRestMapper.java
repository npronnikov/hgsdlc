package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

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

    public RunScheduleController.RunScheduleResponse toResponse(RunScheduleEntity schedule) {
        return new RunScheduleController.RunScheduleResponse(
                schedule.getId(),
                schedule.getProjectId(),
                schedule.getFlowCanonicalName(),
                schedule.getTargetBranch(),
                schedule.getFeatureRequest(),
                schedule.getAiSessionMode() == null ? null : schedule.getAiSessionMode().apiValue(),
                schedule.getPublishMode() == null ? null : schedule.getPublishMode().name().toLowerCase(Locale.ROOT),
                schedule.getGateMode() == null ? null : schedule.getGateMode().name().toLowerCase(Locale.ROOT),
                schedule.getWorkBranch(),
                schedule.getEnvJson(),
                parseOutboundHooks(schedule.getOutboundHooksJson()),
                schedule.isDebugMode(),
                schedule.getCronExpr(),
                schedule.getTimezone(),
                schedule.getOverlapStrategy() == null ? null : schedule.getOverlapStrategy().apiValue(),
                schedule.getStatus() == null ? null : schedule.getStatus().apiValue(),
                schedule.isQueueOnePending(),
                schedule.getLastRunId(),
                schedule.getLastRunStatus(),
                schedule.getLastFireAt(),
                schedule.getNextFireAt(),
                schedule.getCreatedAt(),
                schedule.getUpdatedAt(),
                schedule.getResourceVersion(),
                parseStringList(schedule.getRepositoryAliasesJson()),
                parseStringMap(schedule.getRepositoryAliasMappingJson()),
                schedule.getFlowRepositoryAlias(),
                parseStringMap(schedule.getRepositoryBranchOverridesJson()),
                parseStringMap(schedule.getExternalGateBindingsJson()),
                schedule.getLastLaunchErrorCode(),
                schedule.getLastLaunchErrorMessage()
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

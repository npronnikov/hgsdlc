package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.result.ScheduleLaunchOutcome;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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
                outboundHookEntries(request.outboundHooks()),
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

    /** V12: null-элемент outbound_hooks — 400 с индексом вместо NPE. */
    private List<RunOutboundHookEntry> outboundHookEntries(List<RuntimeController.RunOutboundHookRequest> hooks) {
        if (hooks == null) {
            return List.of();
        }
        ViolationCollector collector = new ViolationCollector();
        List<RunOutboundHookEntry> entries = new ArrayList<>();
        for (int i = 0; i < hooks.size(); i++) {
            RuntimeController.RunOutboundHookRequest hook = hooks.get(i);
            if (hook == null) {
                collector.add(new ValidationViolation(ViolationCodes.REQUIRED,
                        ValidationViolation.Location.BODY,
                        "/outbound_hooks/" + i, "outbound_hooks must not contain null elements", null));
                continue;
            }
            entries.add(new RunOutboundHookEntry(hook.hookId()));
        }
        collector.throwIfAny();
        return List.copyOf(entries);
    }

    public RunScheduleController.RunScheduleResponse toResponse(RunScheduleEntity schedule) {
        return toResponse(schedule, null);
    }

    public RunScheduleController.RunScheduleResponse toResponse(RunScheduleEntity schedule,
                                                                ScheduleLaunchOutcome triggerOutcome) {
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
                parseLastLaunchError(schedule.getLastLaunchErrorJson()),
                toTriggerResult(triggerOutcome)
        );
    }

    /** Safe-проекция сохранённой диагностики; битый JSON не должен ломать read. */
    private Object parseLastLaunchError(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(rawJson);
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> toTriggerResult(ScheduleLaunchOutcome outcome) {
        if (outcome == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (outcome.created()) {
            result.put("status", "created");
            result.put("run_id", outcome.runId() == null ? null : outcome.runId().toString());
            return result;
        }
        result.put("status", "failed");
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", outcome.errorCode());
        try {
            Map<String, Object> projected = objectMapper.readValue(
                    outcome.errorJson() == null ? "{}" : outcome.errorJson(),
                    new TypeReference<Map<String, Object>>() {
                    });
            error.putAll(projected);
            error.put("code", outcome.errorCode());
        } catch (Exception ignored) {
            error.put("message", "Scheduled run could not be created");
        }
        result.put("error", error);
        return result;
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

    private java.util.List<RuntimeController.RunOutboundHookRequest> parseOutboundHooks(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return java.util.List.of();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(rawJson);
            if (!node.isArray()) {
                return java.util.List.of();
            }
            java.util.List<RuntimeController.RunOutboundHookRequest> result = new java.util.ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode item : node) {
                String hookId = item.path("hook_id").asText(null);
                if (hookId != null && !hookId.isBlank()) {
                    result.add(new RuntimeController.RunOutboundHookRequest(java.util.UUID.fromString(hookId)));
                }
            }
            return result;
        } catch (Exception ex) {
            return java.util.List.of();
        }
    }
}

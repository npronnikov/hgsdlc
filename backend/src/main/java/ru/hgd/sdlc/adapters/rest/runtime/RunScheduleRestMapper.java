package ru.hgd.sdlc.adapters.rest.runtime;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.util.Locale;

@Component
public class RunScheduleRestMapper {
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
                request.prCommitStrategy(),
                request.env(),
                request.outboundHooks() == null ? java.util.List.of() : request.outboundHooks().stream()
                        .map(hook -> new ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                request.cronExpr(),
                request.timezone(),
                request.overlapStrategy(),
                request.branchPrefix()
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
                schedule.getPrCommitStrategy() == null ? null : schedule.getPrCommitStrategy().name().toLowerCase(Locale.ROOT),
                schedule.getEnvJson(),
                parseOutboundHooks(schedule.getOutboundHooksJson()),
                schedule.isDebugMode(),
                schedule.getCronExpr(),
                schedule.getTimezone(),
                schedule.getOverlapStrategy() == null ? null : schedule.getOverlapStrategy().apiValue(),
                schedule.getBranchPrefix(),
                schedule.getStatus() == null ? null : schedule.getStatus().apiValue(),
                schedule.isQueueOnePending(),
                schedule.getLastRunId(),
                schedule.getLastRunStatus(),
                schedule.getLastFireAt(),
                schedule.getNextFireAt(),
                schedule.getCreatedAt(),
                schedule.getUpdatedAt(),
                schedule.getResourceVersion()
        );
    }

    private java.util.List<RuntimeController.RunOutboundHookRequest> parseOutboundHooks(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return java.util.List.of();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(rawJson);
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

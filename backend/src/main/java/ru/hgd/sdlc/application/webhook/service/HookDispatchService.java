package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class HookDispatchService {
    private final HookManagementService hookManagementService;
    private final WebhookRepository webhookRepository;
    private final ExecutionRunRepository runs;
    private final ProjectRepository projects;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HookDispatchService(
            HookManagementService hookManagementService,
            WebhookRepository webhookRepository,
            ExecutionRunRepository runs,
            ProjectRepository projects,
            ObjectMapper objectMapper
    ) {
        this.hookManagementService = hookManagementService;
        this.webhookRepository = webhookRepository;
        this.runs = runs;
        this.projects = projects;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Transactional
    public void registerRunHooks(UUID runId, List<UUID> hookIds) {
        if (hookIds == null || hookIds.isEmpty()) {
            return;
        }
        for (UUID hookId : hookIds.stream().distinct().toList()) {
            webhookRepository.findOutboundHookById(hookId)
                    .orElseThrow(() -> new NotFoundException("Outbound hook not found: " + hookId));
            webhookRepository.saveRunOutboundHook(RunOutboundHookEntity.builder()
                    .id(UUID.randomUUID())
                    .runId(runId)
                    .hookId(hookId)
                    .build());
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void dispatch(UUID runId, WebhookEvent event) {
        if (runId == null || event == null || !hookManagementService.isOutboundEnabled()) {
            return;
        }
        RunEntity run = runs.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        List<UUID> selectedHookIds = webhookRepository.findRunOutboundHooks(runId).stream()
                .map(RunOutboundHookEntity::getHookId)
                .toList();
        if (selectedHookIds.isEmpty()) {
            return;
        }
        List<OutboundHookEntity> hooks = webhookRepository.findOutboundHooksByIdInAndEvent(selectedHookIds, event);
        for (OutboundHookEntity hook : hooks) {
            fireHook(run, hook, event);
        }
    }

    private void fireHook(RunEntity run, OutboundHookEntity hook, WebhookEvent event) {
        String payloadJson = toJson(payload(run, event));
        Integer status = null;
        String error = null;
        try {
            HttpRequest request = buildRequest(hook, payloadJson);
            status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException ex) {
            error = ex.getMessage();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            error = ex.getMessage();
        }
        webhookRepository.saveOutboundHookRecord(OutboundHookRecordEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .hookId(hook.getId())
                .event(event)
                .payloadJson(payloadJson)
                .httpStatus(status)
                .error(error)
                .firedAt(Instant.now())
                .build());
    }

    private HttpRequest buildRequest(OutboundHookEntity hook, String payloadJson) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(hook.getUrl()))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json");
        if (hook.getToken() != null && !hook.getToken().isBlank()) {
            builder.header(hook.getHeaderName(), hook.getToken());
        }
        return switch (hook.getMethod()) {
            case "GET" -> builder.GET().build();
            case "PUT" -> builder.PUT(HttpRequest.BodyPublishers.ofString(payloadJson)).build();
            default -> builder.POST(HttpRequest.BodyPublishers.ofString(payloadJson)).build();
        };
    }

    private Map<String, Object> payload(RunEntity run, WebhookEvent event) {
        String projectName = projects.findById(run.getProjectId())
                .map(Project::getName)
                .orElse(null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", event.name());
        payload.put("runId", run.getId());
        payload.put("runStatus", run.getStatus() == null ? null : run.getStatus().name());
        payload.put("flowId", run.getFlowCanonicalName());
        payload.put("projectName", projectName);
        payload.put("publishMode", run.getPublishMode() == null ? null : run.getPublishMode().name());
        if (run.getPrCommitStrategy() != null) {
            payload.put("prCommitStrategy", run.getPrCommitStrategy().name());
        }
        payload.put("targetBranch", run.getTargetBranch());
        payload.put("workBranch", run.getWorkBranch());
        payload.put("prUrl", run.getPrUrl());
        payload.put("startedAt", run.getStartedAt());
        payload.put("finishedAt", run.getFinishedAt());
        payload.put("triggeredBy", run.getCreatedBy());
        return payload;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize webhook payload", ex);
        }
    }
}

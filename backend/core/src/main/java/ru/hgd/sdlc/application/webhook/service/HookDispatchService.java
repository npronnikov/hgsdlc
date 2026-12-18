package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;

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
    private static final Logger log = LoggerFactory.getLogger(HookDispatchService.class);

    private final HookManagementService hookManagementService;
    private final WebhookRepository webhookRepository;
    private final ExecutionRunRepository runs;
    private final ProjectRepository projects;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    /** Журнал действий: необязательная зависимость — сервис собирается вручную в тестах. */
    @Autowired(required = false)
    private IntegrationCallRecorder integrationCalls;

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

    // Deliberately NOT transactional: the HTTP fan-out can hold N x request-timeout, and the
    // per-hook records are independent — one TX here only pooled a connection for the whole
    // loop and rolled back the audit of already-delivered hooks when a later one failed.
    // Each repository call keeps its own short TX (SimpleJpaRepository defaults).
    public void dispatch(UUID runId, WebhookEvent event) {
        if (runId == null || event == null) {
            return;
        }
        RunEntity run = runs.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        UUID projectId = run.getProjectId();
        if (projectId == null || !hookManagementService.isOutboundEnabled(projectId)) {
            return;
        }
        // Resolve the current catalog for this run's project, including existing runs.
        List<OutboundHookEntity> hooks = webhookRepository.findOutboundHooksByProjectIdAndEvent(projectId, event);
        for (OutboundHookEntity hook : hooks) {
            fireHook(run, hook, event);
        }
    }

    private void fireHook(RunEntity run, OutboundHookEntity hook, WebhookEvent event) {
        String payloadJson = "";
        Integer status = null;
        String error = null;
        // текст сбоя до отправки повторяет адрес вебхука или имя заголовка: в журнал идёт только вид сбоя
        String rejectedBy = null;
        try {
            // Serialization inside the try: a payload failure must be recorded per-hook,
            // not abort the remaining deliveries of this dispatch round.
            payloadJson = toJson(payload(run, event));
            HttpRequest request = buildRequest(hook, payloadJson);
            status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException ex) {
            error = ex.getMessage();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            error = ex.getMessage();
            rejectedBy = ex.getClass().getSimpleName();
        }
        try {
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
        } catch (RuntimeException ex) {
            // Best-effort delivery log: a failed write must not stop the remaining hooks.
            log.warn("outbound hook record persist failed runId={} hookId={}", run.getId(), hook.getId(), ex);
        }
        if (integrationCalls != null) {
            boolean delivered = status != null && status >= 200 && status < 300;
            integrationCalls.call("webhook", hook.getDisplayName() == null || hook.getDisplayName().isBlank()
                            ? hook.getName() : hook.getDisplayName(),
                    run.getId(), run.getProjectId(), delivered,
                    status == null ? "transport_error" : "http_" + status,
                    rejectedBy != null ? "Webhook request failed: " + rejectedBy
                            : error == null && !delivered ? "HTTP " + status : error);
        }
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
        payload.put("targetBranch", run.getTargetBranch());
        payload.put("workBranch", run.getWorkBranch());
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

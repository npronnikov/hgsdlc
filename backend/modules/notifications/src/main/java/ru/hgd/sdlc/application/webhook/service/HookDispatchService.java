package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.application.webhook.port.out.NotificationOutboxPort;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDeliveryUseCase;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class HookDispatchService implements NotificationDeliveryUseCase {
    /** Журнал действий: необязательная зависимость — сервис собирается вручную в тестах. */
    @Autowired(required = false)
    private IntegrationCallRecorder integrationCalls;

    private static final Logger log = LoggerFactory.getLogger(HookDispatchService.class);
    private static final int MAX_ATTEMPTS = 12;
    private final WebhookRepository hooks;
    private final NotificationContext context;
    private final NotificationOutboxPort outbox;
    private final ObjectMapper objectMapper;
    private final SecretStorePort secrets;
    private final TransactionTemplate enqueueTransaction;
    private final TransactionTemplate resolveTransaction;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public HookDispatchService(WebhookRepository hooks, NotificationContext context, NotificationOutboxPort outbox,
            ObjectMapper objectMapper, PlatformTransactionManager transactions, SecretStorePort secrets) {
        this.hooks = hooks;
        this.context = context;
        this.outbox = outbox;
        this.objectMapper = objectMapper;
        this.secrets = secrets;
        enqueueTransaction = new TransactionTemplate(transactions);
        resolveTransaction = new TransactionTemplate(transactions);
        resolveTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        resolveTransaction.setReadOnly(true);
    }

    /** Captures the intended destinations and event payload atomically with the Run transition. */
    public List<UUID> enqueue(UUID runId, WebhookEvent event) {
        if (runId == null || event == null) return List.of();
        return enqueueTransaction.execute(status -> {
            var run = context.findRun(runId).orElse(null);
            if (run == null || run.projectId() == null) return List.of();
            var project = context.findProject(run.projectId()).orElse(null);
            if (project == null || !project.outboundEnabled()) return List.of();
            var ids = new ArrayList<UUID>();
            for (var hook : hooks.findOutboundHooksByProjectIdAndEvent(run.projectId(), event)) {
                try {
                    ids.add(outbox.enqueue(runId, hook.getId(), event, objectMapper.writeValueAsString(payload(run, project, event))));
                } catch (JsonProcessingException malformed) {
                    hooks.saveOutboundHookRecord(OutboundHookRecordEntity.builder().id(UUID.randomUUID())
                            .runId(runId).hookId(hook.getId()).event(event).payloadJson("")
                            .error("PAYLOAD_INVALID").firedAt(Instant.now()).build());
                }
            }
            return List.copyOf(ids);
        });
    }

    /** Immediate path after commit; the same durable rows are available to Scheduler on failure. */
    public void deliver(List<UUID> ids) {
        for (UUID id : ids) {
            if (Thread.currentThread().isInterrupted()) return;
            deliverOne(id, true);
        }
    }

    @Override public Summary deliverDue(int limit, Runnable admissionCheck) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid notification batch size");
        long delivered = 0;
        long deferred = 0;
        long failed = 0;
        for (UUID id : outbox.due(limit)) {
            if (Thread.currentThread().isInterrupted()) break;
            admissionCheck.run();
            switch (deliverOne(id, false)) {
                case DELIVERED -> delivered++;
                case DEFERRED -> deferred++;
                case FAILED -> failed++;
                case SKIPPED -> { }
            }
        }
        return new Summary(delivered + deferred + failed, delivered, deferred, failed);
    }

    private Outcome deliverOne(UUID id, boolean immediate) {
        try {
            var claim = outbox.claim(id, immediate).orElse(null);
            if (claim == null) return Outcome.SKIPPED;
            ResolvedDestination resolved;
            try {
                resolved = resolveDestination(claim);
            } catch (SecretUnavailableException unavailable) {
                return outbox.pause(claim, NotificationOutboxPort.PauseReason.SECRET_UNAVAILABLE) ? Outcome.FAILED : Outcome.SKIPPED;
            }
            if (resolved == null) return Outcome.SKIPPED;
            Integer status = null;
            String error = null;
            boolean retry = false;
            try {
                status = http.send(request(claim, resolved), HttpResponse.BodyHandlers.discarding()).statusCode();
                retry = status == 408 || status == 429 || status >= 500;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                error = "INTERRUPTED";
                retry = true;
            } catch (IOException unavailable) {
                error = "TRANSPORT_UNAVAILABLE";
                retry = true;
            } catch (RuntimeException invalid) {
                error = "INVALID_DESTINATION";
            }
            journalCall(claim, status, error);
            if (retry && claim.attempt() < MAX_ATTEMPTS) {
                long seconds = Math.min(900, 5L << Math.min(claim.attempt() - 1, 8));
                return outbox.retry(claim, Duration.ofSeconds(seconds)) ? Outcome.DEFERRED : Outcome.SKIPPED;
            }
            if (retry && error == null) error = "HTTP_RETRY_EXHAUSTED";
            if (!outbox.complete(claim, status, error)) return Outcome.SKIPPED;
            return status != null && status >= 200 && status < 300 ? Outcome.DELIVERED : Outcome.FAILED;
        } catch (RuntimeException unavailable) {
            // A claim without a committed outcome becomes due again when its lease expires.
            log.warn("Notification delivery {} deferred ({})", id, unavailable.getClass().getSimpleName());
            return Outcome.DEFERRED;
        }
    }

    /**
     * Попытка доставки — исходящий вызов в другую систему: событие журнала действий с итогом попытки.
     * Адрес и заголовки не переносятся — только имя вебхука: в них бывают токены.
     */
    private void journalCall(NotificationOutboxPort.Claim claim, Integer status, String error) {
        if (integrationCalls == null) {
            return;
        }
        try {
            OutboundHookEntity hook = hooks.findOutboundHookById(claim.hookId()).orElse(null);
            String name = hook == null ? claim.hookId().toString()
                    : hook.getDisplayName() == null || hook.getDisplayName().isBlank()
                    ? hook.getName() : hook.getDisplayName();
            boolean delivered = status != null && status >= 200 && status < 300;
            integrationCalls.call("webhook", name, claim.runId(), hook == null ? null : hook.getProjectId(), delivered,
                    status == null ? "transport_error" : "http_" + status,
                    error == null && !delivered ? "HTTP " + status : error);
        } catch (RuntimeException journalFailure) {
            log.warn("webhook_activity_record_failed hook_id={}", claim.hookId(), journalFailure);
        }
    }

    private ResolvedDestination resolveDestination(NotificationOutboxPort.Claim claim) {
        var destination = claim.destination();
        if (destination.secretRef() == null) return new ResolvedDestination(destination, null);
        try {
            return resolve(destination);
        } catch (SecretNotFoundException missing) {
            // Rotation can delete the reference after the claim committed. Re-read all destination fields.
            var current = outbox.currentDestination(claim.hookId()).orElse(null);
            if (current == null) return null;
            if (current.secretRef() == null || current.secretRef().equals(destination.secretRef())) throw missing;
            return resolve(current);
        }
    }

    private ResolvedDestination resolve(NotificationOutboxPort.Destination destination) {
        return resolveTransaction.execute(status -> new ResolvedDestination(destination,
                new String(secrets.resolve(destination.secretRef()), StandardCharsets.UTF_8)));
    }

    private HttpRequest request(NotificationOutboxPort.Claim claim, ResolvedDestination resolved) {
        var destination = resolved.destination();
        var builder = HttpRequest.newBuilder(URI.create(destination.url())).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json");
        String key = claim.id().toString();
        if (!"Idempotency-Key".equalsIgnoreCase(destination.headerName())) builder.header("Idempotency-Key", key);
        if (!"X-HGSDLC-Delivery-Id".equalsIgnoreCase(destination.headerName())) builder.header("X-HGSDLC-Delivery-Id", key);
        if (resolved.token() != null && !resolved.token().isBlank()) {
            builder.header(destination.headerName(), resolved.token());
        }
        return switch (destination.method()) {
            case "GET" -> builder.GET().build();
            case "PUT" -> builder.PUT(HttpRequest.BodyPublishers.ofString(claim.payload())).build();
            default -> builder.POST(HttpRequest.BodyPublishers.ofString(claim.payload())).build();
        };
    }

    private Map<String, Object> payload(NotificationContext.RunSnapshot run, NotificationContext.ProjectSettings project,
            WebhookEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", event.name());
        payload.put("runId", run.id());
        payload.put("runStatus", run.status());
        payload.put("flowId", run.flow());
        payload.put("projectName", project.name());
        payload.put("publishMode", run.publishMode());
        payload.put("targetBranch", run.targetBranch());
        payload.put("workBranch", run.workBranch());
        payload.put("startedAt", run.startedAt());
        payload.put("finishedAt", run.finishedAt());
        payload.put("triggeredBy", run.createdBy());
        return payload;
    }

    private record ResolvedDestination(NotificationOutboxPort.Destination destination, String token) {
        @Override public String toString() { return "Resolved notification destination"; }
    }

    private enum Outcome { DELIVERED, DEFERRED, FAILED, SKIPPED }
}

package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerModelCatalogClient implements WorkerModelCatalogRefresh {
    private final WorkerRegistrationQueries registry;
    private final WorkerSettingQueries settings;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WorkerModelCatalogClient(WorkerRegistrationQueries registry, WorkerSettingQueries settings, ObjectMapper mapper) {
        this.registry = registry;
        this.settings = settings;
        this.mapper = mapper;
    }

    @Override
    public boolean refresh(Selection selection, UUID checkId) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return false;
        }
        String credential = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) {
            return false;
        }
        long deadline = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
        var heartbeat = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        var workers = registry.findReadyModelCatalogWorkers(selection.executionProfileKey(), selection.settingsRevision(), heartbeat);
        for (var worker : workers) {
            var endpoint = worker.endpoint();
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                    || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
                continue;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            var identity = worker.identity();
            var payload = new WorkerModelCatalogRequest(identity.workerId(), identity.incarnationId(),
                    selection.codingAgent(), selection.settingsRevision(), checkId);
            try {
                var request = WorkerHttpProtocol.request(endpoint.resolve(WorkerModelCatalogRequest.PATH))
                        .timeout(Duration.ofNanos(remaining))
                        .header(HttpHeaders.AUTHORIZATION, credential)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build();
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status != 409 && status != 404) {
                    return status == 204;
                }
            } catch (ConnectException | HttpConnectTimeoutException unreachable) {
                // The worker never received this request. Try the next current registration.
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return false;
            } catch (IOException unavailable) {
                return false;
            }
        }
        return false;
    }
}

package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

public class WorkerWakeHttpClient implements WorkerWakeSender {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public WorkerWakeHttpClient(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Outcome send(Route destination, UUID runId) {
        URI endpoint = destination.endpoint();
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
            return Outcome.UNAVAILABLE;
        }
        try {
            var identity = destination.identity();
            var payload = new WakeRequest(identity.workerId(), identity.incarnationId());
            var request = HttpRequest.newBuilder(endpoint.resolve("/internal/worker/runs/" + runId + "/wake"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)))
                    .build();
            return switch (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()) {
                case 202 -> Outcome.DELIVERED;
                case 409 -> Outcome.STALE_INCARNATION;
                default -> Outcome.UNAVAILABLE;
            };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Outcome.UNAVAILABLE;
        } catch (IOException failure) {
            return Outcome.UNAVAILABLE;
        }
    }

    record WakeRequest(@JsonProperty("worker_id") String workerId,
                       @JsonProperty("incarnation_id") UUID incarnationId) {}
}

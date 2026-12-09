package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTreeReader;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

public class WorkerRunTreeClient implements RunOwnerTreeReader {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final RunWorkerQueueRepository queue;
    private final WorkerRouteDirectory routes;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WorkerRunTreeClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes, ObjectMapper mapper) {
        this.queue = queue;
        this.routes = routes;
        this.mapper = mapper;
    }

    @Override
    public RunCodeTreeResult read(UUID runId, String path, String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new AuthException("A user credential is required for worker I/O");
        }
        var destination = queue.findOwner(runId).flatMap(routes::lookup)
                .filter(route -> route.state() == State.READY || route.state() == State.DRAINING)
                .orElseThrow(this::unavailable);
        URI endpoint = destination.endpoint();
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
            throw unavailable();
        }
        var identity = destination.identity();
        try {
            var payload = new WorkerRunTreeRequest(identity.workerId(), identity.incarnationId(), path);
            var request = HttpRequest.newBuilder(endpoint.resolve(WorkerRunTreeRequest.PATH.replace("{runId}", runId.toString())))
                    .timeout(REQUEST_TIMEOUT)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(HttpHeaders.CONTENT_TYPE, "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 200) {
                return mapper.readValue(response.body(), RunCodeTreeResult.class);
            }
            if (response.headers().firstValue(WorkerRunTreeRequest.ROUTE_STATUS).filter(WorkerRunTreeRequest.STALE::equals).isPresent()) {
                routes.refreshAfterMismatch(identity);
                throw unavailable();
            }
            throw workerError(response);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private RuntimeException workerError(HttpResponse<byte[]> response) throws IOException {
        return switch (response.statusCode()) {
            case 400 -> new ValidationException(readWorkerMessage(response));
            case 401 -> new AuthException("Worker session authorization expired");
            case 403 -> new AccessDeniedException("Worker denied access to the Run");
            case 404 -> new NotFoundException(readWorkerMessage(response));
            default -> unavailable();
        };
    }

    private String readWorkerMessage(HttpResponse<byte[]> response) throws IOException {
        return mapper.readTree(response.body()).path("error").path("message").asText("Worker request failed");
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned Run worker is unavailable");
    }
}

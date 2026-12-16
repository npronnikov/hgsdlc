package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerObservabilityTransport;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.INCARNATION_HEADER;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.PATH;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.WORKER_HEADER;

@Component
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerObservabilityHttpClient implements WorkerObservabilityTransport {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper mapper;

    public WorkerObservabilityHttpClient(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public WorkerObservation<AcpRuntimeStatusSnapshot> acp(Route route, String authorization) {
        return probe(route, "acp", authorization, new TypeReference<>() {});
    }

    @Override
    public WorkerObservation<DiskSpaceInfo> disk(Route route, String authorization) {
        return probe(route, "disk", authorization, new TypeReference<>() {});
    }

    @Override
    public WorkerObservation<List<SystemJobSchedule>> jobs(Route route, String authorization) {
        return probe(route, "jobs", authorization, new TypeReference<>() {});
    }

    @Override
    public InputStream logs(Route route, String authorization) {
        return open(route, "logs", authorization, MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    private <T> WorkerObservation<T> probe(Route route, String operation, String authorization,
            TypeReference<WorkerObservation<T>> type) {
        try (var body = open(route, operation, authorization, MediaType.APPLICATION_JSON_VALUE)) {
            var observation = mapper.readValue(body, type);
            if (!route.identity().workerId().equals(observation.workerId())
                    || !route.identity().incarnationId().equals(observation.incarnationId())) {
                throw unavailable();
            }
            return observation;
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private InputStream open(Route route, String operation, String authorization, String accept) {
        if (authorization == null || authorization.isBlank()) {
            throw new AuthException("A user credential is required for worker observability");
        }
        URI endpoint = route.endpoint();
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
            throw unavailable();
        }
        var identity = route.identity();
        try {
            var request = WorkerHttpProtocol.request(endpoint.resolve(PATH + operation))
                    .timeout(Duration.ofSeconds(5))
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(HttpHeaders.ACCEPT, accept)
                    .header(WORKER_HEADER, URLEncoder.encode(identity.workerId(), StandardCharsets.UTF_8))
                    .header(INCARNATION_HEADER, identity.incarnationId().toString())
                    .GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() == 200
                    && response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("").startsWith(accept)) {
                return response.body();
            }
            response.body().close();
            if (response.statusCode() == 401) {
                throw new AuthException("The selected worker rejected the credential");
            }
            if (response.statusCode() == 403) {
                throw new ForbiddenException("The selected worker denied access");
            }
            throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    @PreDestroy
    void close() {
        http.shutdownNow();
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The selected worker is unavailable");
    }
}

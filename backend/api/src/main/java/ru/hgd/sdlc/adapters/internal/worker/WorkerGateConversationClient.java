package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.exception.GateWorkerCallException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateConversation;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.GateConversationTimeoutSettings;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationRequest.NDJSON;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationRequest.PATH;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerGateConversationClient implements RunOwnerGateConversation {
    private static final Duration ACP_INITIALIZE_ALLOWANCE = Duration.ofMinutes(4);
    private static final Duration ASSISTANT_MODEL_ALLOWANCE = Duration.ofMinutes(1);
    private static final Duration RESPONSE_MARGIN = Duration.ofSeconds(30);

    private final RunWorkerQueueRepository queue;
    private final WorkerRouteDirectory routes;
    private final ObjectMapper mapper;
    private final Function<String, Duration> responseHeaderTimeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    public WorkerGateConversationClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes, ObjectMapper mapper,
            GateConversationTimeoutSettings settings, @Value(WorkerExecutionMode.V2_EXPRESSION) boolean ownedGateBinding) {
        this(queue, routes, mapper, sessionId -> responseHeaderTimeout(settings, ownedGateBinding, sessionId));
    }

    WorkerGateConversationClient(RunWorkerQueueRepository queue, WorkerRouteDirectory routes, ObjectMapper mapper,
            Function<String, Duration> responseHeaderTimeout) {
        this.queue = queue;
        this.routes = routes;
        this.mapper = mapper;
        this.responseHeaderTimeout = responseHeaderTimeout;
    }

    private static Duration responseHeaderTimeout(GateConversationTimeoutSettings settings, boolean ownedGateBinding,
            String sessionId) {
        if (ownedGateBinding && TextUtil.trimToNull(sessionId) == null) {
            var turnTimeout = Duration.ofSeconds(settings.getAssistantTurnTimeoutSeconds());
            // A cold dedicated session can initialize and open a session before selecting a model and prompting.
            var handshake = Duration.ofSeconds(Math.min(turnTimeout.toSeconds(), ACP_INITIALIZE_ALLOWANCE.toSeconds()));
            return turnTimeout.plus(handshake.multipliedBy(2)).plus(ASSISTANT_MODEL_ALLOWANCE).plus(RESPONSE_MARGIN);
        }
        // An attached session can initialize, load the session, select a model, and prompt.
        var aiTimeout = Duration.ofSeconds(settings.getAiTimeoutSeconds());
        return aiTimeout.multipliedBy(3).plus(ACP_INITIALIZE_ALLOWANCE).plus(RESPONSE_MARGIN);
    }

    @Override
    public GateAskResult ask(UUID runId, UUID gateId, GateAskCommand command, String authorization) {
        return exchange(runId, gateId, "ask", command.sessionId(), authorization, MediaType.APPLICATION_JSON_VALUE,
                identity -> new WorkerGateConversationRequest.Ask(identity, command),
                body -> mapper.readValue(body, GateAskResult.class));
    }

    @Override
    public void streamAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization,
            Consumer<GateAskStreamEvent> events) {
        exchange(runId, gateId, "ask/stream", command.sessionId(), authorization,
                NDJSON + ", " + MediaType.APPLICATION_JSON_VALUE,
                identity -> new WorkerGateConversationRequest.Ask(identity, command), body -> {
                    // Read a line only after its predecessor has been written and flushed by the caller.
                    var lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
                    String line;
                    while ((line = lines.readLine()) != null) {
                        events.accept(mapper.readValue(line, GateAskStreamEvent.class));
                    }
                    return null;
                });
    }

    @Override
    public GateChatModelStateResult models(UUID runId, UUID gateId, String sessionId, String authorization) {
        return exchange(runId, gateId, "models", sessionId, authorization, MediaType.APPLICATION_JSON_VALUE,
                identity -> new WorkerGateConversationRequest.Models(identity, sessionId),
                body -> mapper.readValue(body, GateChatModelStateResult.class));
    }

    private <T> T exchange(UUID runId, UUID gateId, String operation, String sessionId, String authorization,
            String accept, Function<Identity, ?> payload, BodyReader<T> read) {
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
        String path = PATH.replace("{runId}", runId.toString()).replace("{gateId}", gateId.toString()) + operation;
        boolean receivedNotFound = false;
        try {
            // With an InputStream body handler this bounds the wait for headers. The worker owns the turn.
            var request = WorkerHttpProtocol.request(endpoint.resolve(path))
                    .timeout(responseHeaderTimeout.apply(sessionId))
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.ACCEPT, accept)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload.apply(identity))))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            receivedNotFound = response.statusCode() == 404;
            // A downstream write failure exits the reader and immediately closes the worker stream.
            try (var body = response.body()) {
                if (response.statusCode() == 200) {
                    return read.read(body);
                }
                if (WorkerHttpRouteStatus.refreshIfRejected(response, destination, routes)) {
                    throw unavailable();
                }
                throw workerError(response, body);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        } catch (IOException failure) {
            if (!receivedNotFound) {
                routes.refreshAfterFailure(destination);
            }
            throw unavailable();
        }
    }

    private RuntimeException workerError(HttpResponse<?> response, InputStream body) throws IOException {
        int status = response.statusCode();
        if (status < 400 || status >= 600) {
            return unavailable();
        }
        var error = mapper.readValue(body, ApiError.class).error();
        if (error == null || error.code() == null || error.message() == null) {
            return unavailable();
        }
        return new GateWorkerCallException(status, error.code(), error.message(), error.details(),
                response.headers().firstValue(HttpHeaders.RETRY_AFTER).orElse(null));
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned Run worker is unavailable");
    }

    @FunctionalInterface
    private interface BodyReader<T> {
        T read(InputStream body) throws IOException;
    }
}

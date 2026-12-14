package ru.hgd.sdlc.adapters.internal.worker;

import jakarta.servlet.ServletException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;

import java.io.IOException;
import java.util.UUID;

/** Registered by the worker runtime inside its internal service boundary. */
public class WorkerWakeEndpoint {
    private final OwnedRunDispatcher dispatcher;

    public WorkerWakeEndpoint(OwnedRunDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public RouterFunction<ServerResponse> routes() {
        return RouterFunctions.route().POST(WorkerWakeRequest.PATH, this::wake).build();
    }

    private ServerResponse wake(ServerRequest request) throws IOException, ServletException {
        UUID runId;
        Identity target;
        try {
            runId = UUID.fromString(request.pathVariable("runId"));
            var payload = request.body(WorkerWakeRequest.class);
            if (payload == null || payload.incarnationId() == null) {
                return ServerResponse.badRequest().build();
            }
            target = new Identity(payload.workerId(), payload.incarnationId());
        } catch (IllegalArgumentException | HttpMessageNotReadableException ex) {
            return ServerResponse.badRequest().build();
        }
        return dispatcher.wake(target, runId)
                ? ServerResponse.accepted().build()
                : ServerResponse.status(HttpStatus.CONFLICT).build();
    }
}

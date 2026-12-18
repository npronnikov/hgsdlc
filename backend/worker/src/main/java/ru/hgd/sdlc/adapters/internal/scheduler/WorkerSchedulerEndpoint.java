package ru.hgd.sdlc.adapters.internal.scheduler;

import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;

import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol.*;

public final class WorkerSchedulerEndpoint {
    private final WorkerSchedulerReceiver receiver;
    private final SchedulerHttpProtocol protocol;
    private final int privatePort;

    public WorkerSchedulerEndpoint(WorkerSchedulerReceiver receiver, SchedulerHttpProtocol protocol, int privatePort) {
        this.receiver = receiver;
        this.protocol = protocol;
        this.privatePort = privatePort;
    }

    public RouterFunction<ServerResponse> routes() {
        return RouterFunctions.route()
                .POST(EXECUTE_PATH, request -> process(request, Operation.EXECUTE))
                .GET(STATUS_PATH, request -> process(request, Operation.STATUS))
                .POST(WAKE_PATH, request -> process(request, Operation.WAKE))
                .build();
    }

    private ServerResponse process(ServerRequest request, Operation action) {
        if (request.servletRequest().getLocalPort() != privatePort
                || request.uri().getRawQuery() != null) return ServerResponse.status(403).build();
        UUID invocationId;
        SchedulerTarget target;
        try {
            invocationId = UUID.fromString(request.headers().firstHeader(INVOCATION_HEADER));
            target = protocol.verify(request.method().name(), request.servletRequest().getRequestURI(),
                    request.headers().firstHeader(VERSION_HEADER), invocationId,
                    request.headers().firstHeader(WORKER_HEADER), request.headers().firstHeader(INCARNATION_HEADER),
                    request.headers().firstHeader(PROOF_HEADER));
        } catch (NullPointerException | IllegalArgumentException invalid) {
            return ServerResponse.status(403).build();
        }

        WorkerSchedulerReceiver.Response result;
        UUID pathId;
        try {
            pathId = UUID.fromString(request.pathVariable(action == Operation.WAKE ? "runId" : "invocationId"));
        } catch (IllegalArgumentException invalid) {
            return ServerResponse.badRequest().build();
        }
        if (action != Operation.WAKE && !pathId.equals(invocationId)) return ServerResponse.status(409).build();
        result = switch (action) {
            case EXECUTE -> receiver.execute(invocationId, target);
            case STATUS -> receiver.status(invocationId, target);
            case WAKE -> receiver.wake(invocationId, pathId, target);
        };
        var response = ServerResponse.status(result.httpStatus());
        return result.receipt() == null ? response.build() : response.body(result.receipt());
    }

    private enum Operation { EXECUTE, STATUS, WAKE }
}

package ru.hgd.sdlc.adapters.internal.scheduler;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt;
import ru.hgd.sdlc.application.scheduling.SchedulerHttpStatus;
import ru.hgd.sdlc.application.scheduling.SchedulerRunWakeDelivery;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDelivery;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol.*;

public final class HttpSchedulerWorkerDelivery implements SchedulerWorkerDelivery, SchedulerRunWakeDelivery {
    private final WorkerRouteDirectory routes;
    private final SchedulerHttpProtocol protocol;
    private final int privatePort;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public HttpSchedulerWorkerDelivery(WorkerRouteDirectory routes, SchedulerHttpProtocol protocol, int privatePort) {
        this.routes = routes;
        this.protocol = protocol;
        if (privatePort < 1 || privatePort > 65535) throw new IllegalArgumentException("Invalid scheduler private port");
        this.privatePort = privatePort;
    }

    @Override public Optional<UUID> readyIncarnation(String workerId) {
        return routes.lookup(workerId).filter(route -> route.state() == State.READY)
                .map(route -> route.identity().incarnationId());
    }

    @Override public SchedulerDeliveryAttempt.Result execute(SchedulerTaskData task, SchedulerTarget target) {
        return send("POST", EXECUTE_PATH.replace("{invocationId}", task.invocationId().toString()),
                task.invocationId(), target);
    }

    @Override public SchedulerDeliveryAttempt.Result status(UUID invocationId, SchedulerTarget target) {
        return send("GET", STATUS_PATH.replace("{invocationId}", invocationId.toString()), invocationId, target);
    }

    @Override public SchedulerDeliveryAttempt.Result wake(UUID invocationId, UUID runId, SchedulerTarget target) {
        return send("POST", WAKE_PATH.replace("{runId}", runId.toString()), invocationId, target);
    }

    private SchedulerDeliveryAttempt.Result send(String method, String path, UUID invocationId, SchedulerTarget target) {
        var route = routes.lookup(target.workerId()).filter(candidate -> matches(candidate, target)).orElse(null);
        if (route == null) {
            routes.refresh();
            route = routes.lookup(target.workerId()).filter(candidate -> matches(candidate, target)).orElse(null);
        }
        if (route == null) {
            return new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.DEFERRED, null, "WORKER_ROUTE_UNAVAILABLE");
        }
        try {
            URI uri = privateUri(route.endpoint(), path);
            var request = protocol.request(uri, method, invocationId, target)
                    .method(method, HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(5)).build();
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 409) routes.refreshAfterMismatch(route.identity());
            return SchedulerHttpStatus.delivery(status);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IllegalArgumentException | URISyntaxException invalidRoute) {
            return new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.DEFERRED, null, "WORKER_ROUTE_INVALID");
        } catch (IOException unavailable) {
            routes.refreshAfterFailure(route);
        }
        return new SchedulerDeliveryAttempt.Result(SchedulerDeliveryAttempt.Outcome.UNKNOWN, null, "DELIVERY_UNCERTAIN");
    }

    private boolean matches(Route route, SchedulerTarget target) {
        return route.identity().workerId().equals(target.workerId())
                && route.identity().incarnationId().equals(target.incarnationId())
                && route.state() == State.READY;
    }

    private URI privateUri(URI registered, String path) throws URISyntaxException {
        if (registered.getHost() == null || registered.getUserInfo() != null
                || !("http".equals(registered.getScheme()) || "https".equals(registered.getScheme()))) {
            throw new IllegalArgumentException("Invalid registered Worker endpoint");
        }
        return new URI(registered.getScheme(), null, registered.getHost(), privatePort, path, null, null);
    }
}

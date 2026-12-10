package ru.hgd.sdlc.adapters.internal.worker;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;

import java.net.http.HttpResponse;

final class WorkerHttpRouteStatus {
    private WorkerHttpRouteStatus() {}

    static boolean refreshIfRejected(HttpResponse<?> response, Route destination, WorkerRouteDirectory routes) {
        int status = response.statusCode();
        if (status == 502 || status == 504 || response.headers().firstValue(WorkerRunWorkspaceRequest.ROUTE_STATUS)
                .filter(WorkerRunWorkspaceRequest.STALE::equals).isPresent()) {
            routes.refreshAfterFailure(destination);
            return true;
        }
        // A missing endpoint and an application-level 404 can have the same error envelope.
        return status == 404 && routes.refreshAfterFailure(destination);
    }
}

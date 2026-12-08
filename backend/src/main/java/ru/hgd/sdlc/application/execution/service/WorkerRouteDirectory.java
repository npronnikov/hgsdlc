package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

public class WorkerRouteDirectory {
    private final WorkerRegistryRepository registry;
    private final Clock clock;
    private volatile Snapshot current = new Snapshot(Map.of(), null);

    public WorkerRouteDirectory(WorkerRegistryRepository registry) {
        this(registry, Clock.systemUTC());
    }

    WorkerRouteDirectory(WorkerRegistryRepository registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    public Optional<Route> lookup(String workerId) {
        Snapshot observed = current;
        Route route = observed.routes().get(workerId);
        if (route == null) {
            route = refresh(observed).routes().get(workerId);
        }
        return Optional.ofNullable(route);
    }

    public void refresh() {
        refresh(current);
    }

    public void refreshIfDue(Duration interval) {
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("Worker registry refresh interval must be positive");
        }
        Snapshot observed = current;
        if (observed.refreshedAt() == null || !observed.refreshedAt().plus(interval).isAfter(clock.instant())) {
            refresh(observed);
        }
    }

    /** Refreshes after the destination rejected the cached incarnation, without repeating the request. */
    public void refreshAfterMismatch(Identity rejected) {
        Snapshot observed = current;
        Route route = observed.routes().get(rejected.workerId());
        if (route == null || rejected.equals(route.identity())) {
            refresh(observed);
        }
    }

    private synchronized Snapshot refresh(Snapshot observed) {
        if (current == observed) {
            Map<String, Route> routes = registry.findRoutes().stream()
                    .collect(Collectors.toUnmodifiableMap(route -> route.identity().workerId(), route -> route));
            current = new Snapshot(routes, clock.instant());
        }
        return current;
    }

    private record Snapshot(Map<String, Route> routes, Instant refreshedAt) {}
}

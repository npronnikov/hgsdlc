package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

public class WorkerRouteDirectory {
    private static final Logger log = LoggerFactory.getLogger(WorkerRouteDirectory.class);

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

    /** Refreshes for subsequent HTTP requests and reports a change of destination or reachability. */
    public boolean refreshAfterFailure(Route failed) {
        String workerId = failed.identity().workerId();
        Snapshot observed = current;
        if (sameHttpDestination(failed, observed.routes().get(workerId))) {
            try {
                refresh(observed);
            } catch (DataAccessException failure) {
                log.debug("Worker route refresh deferred for {} ({})", workerId, failure.getClass().getSimpleName());
            }
        }
        return !sameHttpDestination(failed, current.routes().get(workerId));
    }

    private static boolean sameHttpDestination(Route attempted, Route registered) {
        return registered != null && attempted.identity().equals(registered.identity())
                && Objects.equals(attempted.endpoint(), registered.endpoint())
                && (attempted.state() == registered.state()
                        || (servesOwnedRequests(attempted.state()) && servesOwnedRequests(registered.state())));
    }

    private static boolean servesOwnedRequests(State state) {
        return state == State.READY || state == State.DRAINING;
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

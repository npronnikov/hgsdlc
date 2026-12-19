package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class WorkerRouteDirectory implements WorkerRoutingQueries {
    private static final Logger log = LoggerFactory.getLogger(WorkerRouteDirectory.class);

    private final WorkerRegistryRepository registry;
    private final Clock clock;
    private final Supplier<Duration> ttl;
    private volatile Snapshot current = new Snapshot(Map.of(), Instant.MIN);

    public WorkerRouteDirectory(WorkerRegistryRepository registry) {
        this(registry, Clock.systemUTC(), () -> WorkerScheduleTimers.DEFAULT_ROUTE_TTL);
    }

    public WorkerRouteDirectory(WorkerRegistryRepository registry, WorkerSettingQueries settings) {
        this(registry, Clock.systemUTC(), () -> WorkerScheduleTimers.routeTtl(settings::findById));
    }

    WorkerRouteDirectory(WorkerRegistryRepository registry, Clock clock, Supplier<Duration> ttl) {
        this.registry = registry;
        this.clock = clock;
        this.ttl = ttl;
    }

    @Override
    public Optional<WorkerRoute> findRoute(String workerId) {
        return lookup(workerId).map(route -> new WorkerRoute(
                new WorkerIdentity(route.identity().workerId(), route.identity().incarnationId()), route.endpoint()));
    }

    @Override
    public void refreshAfterRouteMismatch(WorkerIdentity rejected) {
        refreshAfterMismatch(new Identity(rejected.workerId(), rejected.incarnationId()));
    }

    public Optional<Route> lookup(String workerId) {
        Snapshot observed = current;
        Route route = observed.routes().get(workerId);
        if (route == null || !observed.refreshAfter().isAfter(clock.instant())) {
            try {
                route = refresh(observed).routes().get(workerId);
            } catch (DataAccessException failure) {
                if (route == null) {
                    throw failure;
                }
                log.debug("Worker route refresh deferred for {} ({})", workerId, failure.getClass().getSimpleName());
            }
        }
        return Optional.ofNullable(route);
    }

    public void refresh() {
        refresh(current);
    }

    public List<Route> refreshRoutes() {
        return List.copyOf(refresh(current).routes().values());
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
            current = new Snapshot(routes, clock.instant().plus(ttl.get()));
        }
        return current;
    }

    private record Snapshot(Map<String, Route> routes, Instant refreshAfter) {}
}

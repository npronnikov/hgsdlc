package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerIdentity;
import ru.hgd.sdlc.application.execution.port.in.WorkerRoutingQueries.WorkerRoute;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerRouteDirectoryTest {
    @Test
    void lookupRefreshesAtTtlAndUsesTheCurrentIntervalForTheNextSnapshot() {
        var clock = mock(Clock.class);
        var registry = mock(WorkerRegistryRepository.class);
        var original = route("http://worker-0.old.svc:8080");
        var replacement = route("http://worker-0.new.svc:8080");
        var third = route("http://worker-0.third.svc:8080");
        var ttl = new AtomicReference<>(Duration.ofSeconds(60));
        var started = Instant.parse("2026-01-01T00:00:00Z");
        when(clock.instant()).thenReturn(started);
        when(registry.findRoutes()).thenReturn(List.of(original), List.of(replacement), List.of(third));
        var directory = new WorkerRouteDirectory(registry, clock, ttl::get);

        assertEquals(original, directory.lookup("worker-0").orElseThrow());
        when(clock.instant()).thenReturn(started.plusSeconds(59));
        assertEquals(original, directory.lookup("worker-0").orElseThrow());

        ttl.set(Duration.ofSeconds(30));
        when(clock.instant()).thenReturn(started.plusSeconds(60));
        assertEquals(replacement, directory.lookup("worker-0").orElseThrow());
        when(clock.instant()).thenReturn(started.plusSeconds(89));
        assertEquals(replacement, directory.lookup("worker-0").orElseThrow());
        when(clock.instant()).thenReturn(started.plusSeconds(90));
        assertEquals(third, directory.lookup("worker-0").orElseThrow());
        verify(registry, times(3)).findRoutes();
    }

    @Test
    void publicRoutingContractUsesSharedCacheAndRefreshesOnlyRejectedIncarnation() {
        var registry = mock(WorkerRegistryRepository.class);
        var original = route("http://worker-0.old.svc:8080");
        var replacement = route("http://worker-0.new.svc:8080");
        when(registry.findRoutes()).thenReturn(List.of(original), List.of(replacement));
        var directory = new WorkerRouteDirectory(registry);
        WorkerRoutingQueries routes = directory;

        var originalAddress = new WorkerRoute(new WorkerIdentity(original.identity().workerId(),
                original.identity().incarnationId()), original.endpoint());
        var replacementAddress = new WorkerRoute(new WorkerIdentity(replacement.identity().workerId(),
                replacement.identity().incarnationId()), replacement.endpoint());
        assertEquals(original, directory.lookup("worker-0").orElseThrow());
        assertEquals(originalAddress, routes.findRoute("worker-0").orElseThrow());
        routes.refreshAfterRouteMismatch(originalAddress.identity());
        assertEquals(replacementAddress, routes.findRoute("worker-0").orElseThrow());
        assertEquals(replacement, directory.lookup("worker-0").orElseThrow());

        routes.refreshAfterRouteMismatch(originalAddress.identity());
        assertEquals(replacementAddress, routes.findRoute("worker-0").orElseThrow());
        verify(registry, times(2)).findRoutes();
    }

    @Test
    void publicRoutingContractKeepsCachedRouteDuringDatabaseFailure() {
        var clock = mock(Clock.class);
        var registry = mock(WorkerRegistryRepository.class);
        var original = route("http://worker-0.svc:8080");
        var started = Instant.parse("2026-01-01T00:00:00Z");
        when(clock.instant()).thenReturn(started);
        when(registry.findRoutes()).thenReturn(List.of(original))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));
        WorkerRoutingQueries routes = new WorkerRouteDirectory(registry, clock, () -> Duration.ofSeconds(60));

        var cached = routes.findRoute("worker-0").orElseThrow();
        when(clock.instant()).thenReturn(started.plusSeconds(60));
        assertEquals(cached, routes.findRoute("worker-0").orElseThrow());
        assertThrows(DataAccessResourceFailureException.class, () -> routes.findRoute("unknown"));
    }

    @Test
    void lateHttpFailureDoesNotRefreshAReplacementAddressForTheSameIncarnation() {
        var registry = mock(WorkerRegistryRepository.class);
        var original = route("http://worker-0.old.svc:8080");
        var replacement = new Route(original.identity(), URI.create("http://worker-0.new.svc:8080"), State.READY);
        when(registry.findRoutes()).thenReturn(List.of(original), List.of(replacement));
        var directory = new WorkerRouteDirectory(registry);
        assertEquals(original, directory.lookup("worker-0").orElseThrow());

        directory.refreshAfterFailure(original);
        directory.refreshAfterFailure(original);

        assertEquals(replacement, directory.lookup("worker-0").orElseThrow());
        verify(registry, times(2)).findRoutes();
    }

    @Test
    void failureStillRefreshesIfOnlyDrainWasCachedAndTheIncarnationHasSinceChanged() {
        var registry = mock(WorkerRegistryRepository.class);
        var original = route("http://worker-0.svc:8080");
        var draining = new Route(original.identity(), original.endpoint(), State.DRAINING);
        var replacement = route(original.endpoint().toString());
        when(registry.findRoutes()).thenReturn(List.of(original), List.of(draining), List.of(replacement));
        var directory = new WorkerRouteDirectory(registry);
        assertEquals(original, directory.lookup("worker-0").orElseThrow());

        directory.refresh();
        assertEquals(draining, directory.lookup("worker-0").orElseThrow());
        assertTrue(directory.refreshAfterFailure(original));

        assertEquals(replacement, directory.lookup("worker-0").orElseThrow());
        verify(registry, times(3)).findRoutes();
    }

    @Test
    void concurrentMissesShareOneSnapshotReadEvenIfTheWorkerIsStillUnknown() throws Exception {
        var registry = mock(WorkerRegistryRepository.class);
        var directory = new WorkerRouteDirectory(registry);
        var querying = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondThread = new AtomicReference<Thread>();
        when(registry.findRoutes()).thenAnswer(invocation -> {
            querying.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return List.of();
        });

        try (var pool = Executors.newSingleThreadExecutor();
             var waiter = Executors.newSingleThreadExecutor(task -> {
                 var thread = new Thread(task, "worker-route-refresh-waiter");
                 secondThread.set(thread);
                 return thread;
             })) {
            var first = pool.submit(() -> directory.lookup("unknown"));
            try {
                assertTrue(querying.await(5, TimeUnit.SECONDS));
                var second = waiter.submit(() -> directory.lookup("unknown"));
                await().atMost(Duration.ofSeconds(5))
                        .until(() -> secondThread.get().getState() == Thread.State.BLOCKED);
                release.countDown();
                assertTrue(first.get(5, TimeUnit.SECONDS).isEmpty());
                assertTrue(second.get(5, TimeUnit.SECONDS).isEmpty());
            } finally {
                release.countDown();
            }
        }
        verify(registry).findRoutes();
    }

    private Route route(String endpoint) {
        return new Route(new Identity("worker-0", UUID.randomUUID()), URI.create(endpoint), State.READY);
    }
}

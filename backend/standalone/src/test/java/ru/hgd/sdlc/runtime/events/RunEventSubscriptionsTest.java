package ru.hgd.sdlc.runtime.events;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewRestMapper;
import ru.hgd.sdlc.adapters.rest.events.RunEventSubscriptions;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.event.RunProjection;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;
import ru.hgd.sdlc.application.execution.port.in.RunEventProjectionQuery;
import ru.hgd.sdlc.eventstream.BoundedSseHub;
import ru.hgd.sdlc.eventstream.ResyncReason;
import ru.hgd.sdlc.eventstream.RunEventFeed;

import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RunEventSubscriptionsTest {
    private final UUID run = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID team = UUID.randomUUID();
    private final RunEventProjectionQuery query = mock(RunEventProjectionQuery.class);
    private final RunEventFeed feed = mock(RunEventFeed.class);
    private final BoundedSseHub hub = mock(BoundedSseHub.class);
    private final Map<BoundedSseHub.Frame, CapturedFrame> frames = new IdentityHashMap<>();
    private final List<Runnable> snapshots = new ArrayList<>();
    private RunEventSubscriptions subscriptions;
    private final RunProjectionFilter details = new RunProjectionFilter(Set.of(run), Set.of(), null, Set.of(), null, null, null, 0, 20);

    @BeforeEach
    void setup() {
        when(feed.state()).thenReturn(new RunEventFeed.State(true, 1));
        when(feed.subscribe(any())).thenReturn(() -> {});
        when(hub.submitSnapshot(any(), any())).thenAnswer(call -> snapshots.add(call.getArgument(1)));
        when(hub.maxPendingFrames()).thenReturn(64);
        when(hub.maxPendingBytes()).thenReturn(2 * 1024 * 1024);
        when(hub.frame(anyString(), any())).thenAnswer(call -> {
            var frame = mock(BoundedSseHub.Frame.class);
            frames.put(frame, new CapturedFrame(call.getArgument(0), call.getArgument(1)));
            return frame;
        });
        subscriptions = new RunEventSubscriptions(feed, hub, query, mock(OverviewQueryUseCase.class), new OverviewRestMapper());
    }

    @AfterEach
    void close() {
        subscriptions.close();
    }

    @Test
    void registersBeforeSnapshotAndDrainsOnlyNewerChanges() {
        var client = open(details);
        when(query.snapshot(details, team)).thenReturn(snapshot(1));
        when(query.changedRuns(anyCollection(), eq(true))).thenReturn(List.of(projection(2)));
        subscriptions.onChanges(batch(2, RunChangeKind.RUN_CHANGED));
        verifyNoInteractions(query);
        snapshots.getFirst().run();
        assertEquals(List.of("run.snapshot", "run.updated"), client.names());
        assertEquals(2L, ((RunProjection) client.deliveries.getLast().payload()).revision());
        assertEquals(Set.of(RunChangeKind.RUN_CHANGED), ((RunProjection) client.deliveries.getLast().payload()).changes());
        verify(query, times(1)).changedRuns(anyCollection(), eq(true));
    }

    @Test
    void newerProjectionCarriesAllSectionVersionsEvenWhenOlderNotificationArrivesFirst() {
        when(query.snapshot(details, team)).thenReturn(snapshot(1));
        var client = open(details);
        snapshots.getFirst().run();
        when(query.changedRuns(anyCollection(), eq(true))).thenReturn(List.of(projection(3,
                new RunProjection.SectionRevisions(1, 2, 3, 1, 1, 1))));
        subscriptions.onChanges(batch(2, RunChangeKind.GATE_CHANGED));
        var update = (RunProjection) client.deliveries.getLast().payload();
        assertEquals(3L, update.revision());
        assertEquals(Set.of(RunChangeKind.GATE_CHANGED), update.changes());
        assertEquals(new RunProjection.SectionRevisions(1, 2, 3, 1, 1, 1), update.sectionRevisions());
        subscriptions.onChanges(batch(3, RunChangeKind.AUDIT_CHANGED));
        subscriptions.onChanges(batch(2, RunChangeKind.GATE_CHANGED));
        assertEquals(List.of("run.snapshot", "run.updated"), client.names());
    }

    @Test
    void singleProjectionAcrossSubscribersAndNoReadWithoutSubscribers() {
        subscriptions.onChanges(batch(2, RunChangeKind.RUN_CHANGED));
        verifyNoInteractions(query);
        when(query.snapshot(details, team)).thenReturn(snapshot(1));
        var first = open(details);
        var second = open(details);
        snapshots.forEach(Runnable::run);
        when(query.changedRuns(anyCollection(), eq(true))).thenReturn(List.of(projection(2)));
        subscriptions.onChanges(batch(2, RunChangeKind.ATTEMPT_CHANGED));
        verify(query, times(1)).changedRuns(anyCollection(), eq(true));
        assertSame(first.sentFrames.getLast(), second.sentFrames.getLast());
        subscriptions.onChanges(batch(3, RunChangeKind.REMOVED));
        assertEquals(List.of("run.snapshot", "run.updated", "run.removed"), first.names());
        assertEquals(first.names(), second.names());
        verify(query, times(1)).changedRuns(anyCollection(), eq(true));
        subscriptions.onChanges(batch(2, RunChangeKind.RUN_CHANGED));
        assertEquals(3, first.deliveries.size());
        assertEquals(3, second.deliveries.size());
        verify(query, times(1)).changedRuns(anyCollection(), eq(true));
    }

    @Test
    void groupedListRefreshEmitsVisibleDeltasAndAuthoritativeReplacement() {
        var filter = new RunProjectionFilter(Set.of(), Set.of(project), null, Set.of(), null, false, null, 0, 10);
        var counts = new RunEventProjectionQuery.Counts(1, Map.of("QUEUED", 1L));
        when(query.snapshot(filter, team)).thenReturn(new RunEventProjectionQuery.Snapshot(List.of(projection(1)), counts));
        var first = open(filter);
        var second = open(filter);
        snapshots.forEach(Runnable::run);
        clearInvocations(query);
        when(query.snapshot(filter, team)).thenReturn(new RunEventProjectionQuery.Snapshot(List.of(projection(2)), counts));
        subscriptions.onChanges(batch(2, RunChangeKind.GATE_CHANGED));
        verify(query, times(1)).snapshot(filter, team);
        assertEquals(List.of("run.snapshot", "run.updated"), first.names());
        assertSame(first.sentFrames.getLast(), second.sentFrames.getLast());
        when(query.snapshot(filter, team)).thenReturn(new RunEventProjectionQuery.Snapshot(List.of(),
                new RunEventProjectionQuery.Counts(0, Map.of())));
        subscriptions.onChanges(batch(3, RunChangeKind.REMOVED));
        assertEquals(List.of("run.snapshot", "run.updated", "run.removed", "run.snapshot"), first.names());
        assertEquals(first.names(), second.names());
        verify(query, never()).changedRuns(anyCollection(), anyBoolean());
    }

    @Test
    void oversizedSnapshotResyncsBeforeAnyPartialSnapshotIsQueued() {
        when(hub.maxPendingFrames()).thenReturn(1);
        when(query.snapshot(details, team)).thenReturn(snapshot(1));
        var client = open(details);
        snapshots.getFirst().run();
        assertTrue(client.deliveries.isEmpty());
        verify(client.connection).resync(ResyncReason.SNAPSHOT_LIMIT);
    }

    @Test
    void pendingFramesCarryLiveAuthorizationAndListenerGenerationGuard() {
        when(query.snapshot(details, team)).thenReturn(snapshot(1));
        var client = open(details);
        snapshots.getFirst().run();
        assertTrue(client.guards.getFirst().getAsBoolean());
        when(client.access.active()).thenReturn(false);
        assertFalse(client.guards.getFirst().getAsBoolean());
        when(client.access.active()).thenReturn(true);
        when(feed.state()).thenReturn(new RunEventFeed.State(true, 2));
        assertFalse(client.guards.getFirst().getAsBoolean());
        subscriptions.onResync(ResyncReason.LISTENER_RECONNECTED, feed.state());
        verify(client.connection).resync(ResyncReason.LISTENER_RECONNECTED);
        var replacement = open(details);
        snapshots.getLast().run();
        subscriptions.onResync(ResyncReason.LISTENER_RECONNECTED, feed.state());
        verify(replacement.connection, never()).resync(any());
    }

    private Client open(RunProjectionFilter filter) {
        var access = mock(RunStreamAccess.Handle.class);
        when(access.scope()).thenReturn(new RunStreamAccess.Scope(UUID.randomUUID(), team, false, Set.of("DEV"), Set.of(project)));
        when(access.active()).thenReturn(true);
        var connection = mock(BoundedSseHub.Connection.class);
        var client = new Client(connection, access);
        when(connection.send(any(BoundedSseHub.Frame.class), any())).thenAnswer(call -> {
            BoundedSseHub.Frame frame = call.getArgument(0);
            client.sentFrames.add(frame);
            client.deliveries.add(frames.get(frame));
            client.guards.add(call.getArgument(1));
            return true;
        });
        var emitter = new SseEmitter();
        when(hub.open(emitter)).thenReturn(connection);
        subscriptions.open(emitter, filter, false, access);
        return client;
    }

    private RunEventFeed.Batch batch(long revision, RunChangeKind kind) {
        return new RunEventFeed.Batch(1, List.of(new RunChangedEvent(1, run, project, revision, Set.of(kind), Instant.now())));
    }

    private RunEventProjectionQuery.Snapshot snapshot(long revision) {
        return new RunEventProjectionQuery.Snapshot(List.of(projection(revision)), null);
    }

    private RunEventProjectionQuery.ScopedProjection projection(long revision) {
        return projection(revision, new RunProjection.SectionRevisions(1, revision, revision, revision, revision, revision));
    }

    private RunEventProjectionQuery.ScopedProjection projection(long revision, RunProjection.SectionRevisions sections) {
        return new RunEventProjectionQuery.ScopedProjection(new RunProjection(1, run, project, "Project", revision,
                "QUEUED", "node", null, null, Instant.EPOCH, null, null, null, "alice", "flow@1", "RUN_CONSOLE",
                false, "main", "work", "LOCAL", "PENDING", null, null, "worker-1", "request", 1, 0L,
                null, List.of(), true, List.of(), true, sections, null), team);
    }

    private static final class Client {
        private final BoundedSseHub.Connection connection;
        private final RunStreamAccess.Handle access;
        private final List<BoundedSseHub.Frame> sentFrames = new ArrayList<>();
        private final List<CapturedFrame> deliveries = new ArrayList<>();
        private final List<BooleanSupplier> guards = new ArrayList<>();
        private Client(BoundedSseHub.Connection connection, RunStreamAccess.Handle access) {
            this.connection = connection;
            this.access = access;
        }
        private List<String> names() {
            return deliveries.stream().map(CapturedFrame::name).toList();
        }
    }

    private record CapturedFrame(String name, Object payload) {}
}

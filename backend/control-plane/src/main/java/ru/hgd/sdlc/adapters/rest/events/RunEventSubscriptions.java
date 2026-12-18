package ru.hgd.sdlc.adapters.rest.events;

import ru.hgd.sdlc.application.dashboard.OverviewActors;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewController;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewRestMapper;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.event.RunProjection;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;
import ru.hgd.sdlc.application.execution.port.in.RunEventProjectionQuery;
import ru.hgd.sdlc.eventstream.BoundedSseHub;
import ru.hgd.sdlc.eventstream.ResyncReason;
import ru.hgd.sdlc.eventstream.RunEventFeed;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Registers before snapshot, reads only interested Run changes and shares frames across equivalent subscriptions. */
public final class RunEventSubscriptions implements RunEventFeed.Sink, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RunEventSubscriptions.class);
    private static final int BUFFERED_CHANGES = 512;
    private static final int PROJECTION_BATCH = 200;
    private static final int SNAPSHOT_FRAME_RUNS = 20;
    private final RunEventFeed feed;
    private final BoundedSseHub hub;
    private final RunEventProjectionQuery query;
    private final OverviewQueryUseCase overview;
    private final OverviewRestMapper overviewMapper;
    private final RunEventFeed.Subscription feedSubscription;
    private final ConcurrentMap<UUID, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final ConcurrentMap<SnapshotKey, CompletableFuture<SnapshotPayload>> snapshots = new ConcurrentHashMap<>();
    private final AtomicLong snapshotSequence = new AtomicLong();
    private final ScheduledExecutorService overviewRefresh = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("run-event-overview-refresh").factory());

    public RunEventSubscriptions(RunEventFeed feed, BoundedSseHub hub, RunEventProjectionQuery query,
                                 OverviewQueryUseCase overview, OverviewRestMapper overviewMapper) {
        this.feed = feed;
        this.hub = hub;
        this.query = query;
        this.overview = overview;
        this.overviewMapper = overviewMapper;
        this.feedSubscription = feed.subscribe(this);
        overviewRefresh.scheduleWithFixedDelay(this::refreshOverview, 30, 30, TimeUnit.SECONDS);
    }

    public void open(SseEmitter emitter, RunProjectionFilter filter, boolean overviewView, RunStreamAccess.Handle access) {
        var connection = hub.open(emitter);
        RunEventFeed.State state = feed.state();
        var subscription = new Subscription(UUID.randomUUID(), filter, overviewView, access, connection, state.generation());
        subscriptions.put(subscription.id, subscription);
        connection.onCancel(() -> {
            subscriptions.remove(subscription.id, subscription);
            access.close();
        });
        access.onInvalidation(() -> connection.resync(ResyncReason.SCOPE_CHANGED));
        if (!state.ready() || !generationCurrent(subscription)) {
            connection.resync(ResyncReason.LISTENER_RECONNECTED);
            return;
        }
        // The subscriber is registered while INITIALIZING, before any read transaction begins.
        if (!hub.submitSnapshot(connection, () -> initialSnapshot(subscription))) {
            connection.resync(ResyncReason.SNAPSHOT_LIMIT);
        }
    }

    private void initialSnapshot(Subscription subscription) {
        try {
            if (!eligible(subscription)) {
                return;
            }
            SnapshotPayload payload = snapshot(subscription);
            List<RunChangedEvent> pending;
            synchronized (subscription) {
                if (!applySnapshot(subscription, payload)) {
                    return;
                }
                subscription.initializing = false;
                pending = List.copyOf(subscription.pending.values());
                subscription.pending.clear();
            }
            if (!pending.isEmpty()) {
                deliver(List.of(subscription), pending);
            }
        } catch (SnapshotLimitException tooLarge) {
            subscription.connection.resync(ResyncReason.SNAPSHOT_LIMIT);
        } catch (RuntimeException failure) {
            projectionFailed(List.of(subscription), failure);
        }
    }

    @Override
    public void onChanges(RunEventFeed.Batch batch) {
        if (subscriptions.isEmpty()) {
            return;
        }
        List<Subscription> interested = new ArrayList<>();
        for (Subscription subscription : subscriptions.values()) {
            if (subscription.generation != batch.generation() || !eligible(subscription)) {
                continue;
            }
            synchronized (subscription) {
                boolean any = false;
                for (RunChangedEvent change : batch.changes()) {
                    if (!interestedIn(subscription, change)) {
                        continue;
                    }
                    any = true;
                    if (subscription.initializing) {
                        subscription.pending.merge(change.runId(), change,
                                (old, next) -> old.revision() >= next.revision() ? old : next);
                    }
                }
                if (subscription.initializing) {
                    if (subscription.pending.size() > BUFFERED_CHANGES) {
                        subscription.pending.clear();
                        subscription.connection.resync(ResyncReason.QUEUE_OVERFLOW);
                    }
                } else if (any) {
                    interested.add(subscription);
                }
            }
        }
        if (!interested.isEmpty()) {
            try {
                deliver(interested, batch.changes());
            } catch (RuntimeException failure) {
                projectionFailed(interested, failure);
            }
        }
    }

    @Override
    public void onResync(ResyncReason reason, RunEventFeed.State state) {
        for (Subscription subscription : subscriptions.values()) {
            if (!state.ready() || subscription.generation != state.generation()) {
                subscription.connection.resync(reason);
            }
        }
    }

    private void deliver(List<Subscription> targets, List<RunChangedEvent> changes) {
        List<Subscription> details = targets.stream().filter(s -> s.filter.detail() && !s.overviewView).toList();
        Map<SnapshotKey, List<Subscription>> groups = new LinkedHashMap<>();
        for (Subscription subscription : targets) {
            if (!subscription.filter.detail() || subscription.overviewView) {
                groups.computeIfAbsent(snapshotKey(subscription), ignored -> new ArrayList<>()).add(subscription);
            }
        }
        if (!details.isEmpty()) {
            deliverDetails(details, changes);
        }
        for (List<Subscription> group : groups.values()) {
            deliverSnapshotGroup(group, changes);
        }
    }

    private void deliverDetails(List<Subscription> details, List<RunChangedEvent> changes) {
        Set<UUID> updatedIds = new LinkedHashSet<>();
        for (RunChangedEvent change : changes) {
            if (change.changes().contains(RunChangeKind.REMOVED)) {
                continue;
            }
            if (details.stream().anyMatch(s -> eligible(s) && interested(s, change))) {
                updatedIds.add(change.runId());
            }
        }
        Map<UUID, RunEventProjectionQuery.ScopedProjection> projections = new HashMap<>();
        List<UUID> ids = List.copyOf(updatedIds);
        for (int i = 0; i < ids.size(); i += PROJECTION_BATCH) {
            List<UUID> batch = ids.subList(i, Math.min(i + PROJECTION_BATCH, ids.size()));
            for (var projection : query.changedRuns(batch, true)) {
                projections.put(projection.projection().runId(), projection);
            }
        }
        // Serialized frames are reusable: authorization is evaluated independently at each pending write.
        Map<UUID, BoundedSseHub.Frame> frames = new HashMap<>();
        Map<UUID, BoundedSseHub.Frame> removals = new HashMap<>();
        for (RunChangedEvent change : changes) {
            for (Subscription subscription : details) {
                synchronized (subscription) {
                    if (!eligible(subscription) || !interestedIn(subscription, change)) {
                        continue;
                    }
                    long observed = subscription.revisions.getOrDefault(change.runId(), -1L);
                    if (observed >= change.revision()) {
                        continue;
                    }
                    if (change.changes().contains(RunChangeKind.REMOVED)) {
                        if (subscription.visible.remove(change.runId())) {
                            var frame = removals.computeIfAbsent(change.runId(), ignored -> hub.frame("run.removed",
                                    new Removed(1, change.runId(), change.revision())));
                            if (subscription.connection.send(frame, guard(subscription))) {
                                subscription.revisions.put(change.runId(), change.revision());
                            }
                        }
                        continue;
                    }
                    var scoped = projections.get(change.runId());
                    if (scoped == null || scoped.projection().revision() < change.revision()) {
                        feed.recordProjectionFailure();
                        subscription.connection.resync(ResyncReason.PROJECTION_FAILED);
                        continue;
                    }
                    var projection = scoped.projection();
                    if (!subscription.access.scope().allows(projection.projectId(), scoped.teamId())) {
                        if (subscription.visible.contains(projection.runId())) {
                            subscription.connection.resync(ResyncReason.SCOPE_CHANGED);
                        }
                        continue;
                    }
                    if (observed >= projection.revision()) {
                        continue;
                    }
                    var frame = frames.computeIfAbsent(projection.runId(), ignored -> hub.frame("run.updated", projection.withChanges(change.changes())));
                    if (subscription.connection.send(frame, guard(subscription))) {
                        subscription.revisions.put(projection.runId(), projection.revision());
                        subscription.visible.add(projection.runId());
                    }
                }
            }
        }
    }

    private void deliverSnapshotGroup(List<Subscription> group, List<RunChangedEvent> changes) {
        // Re-evaluate the page and its counts together, once per normalized filter/authorization scope.
        // A changed Run outside the old page may have entered it; the replacement snapshot is authoritative.
        Subscription representative = group.stream().filter(this::eligible).findFirst().orElse(null);
        if (representative == null) {
            return;
        }
        try {
            SnapshotPayload payload = snapshot(representative);
            Map<UUID, BoundedSseHub.Frame> updates = new HashMap<>();
            Map<UUID, BoundedSseHub.Frame> removals = new HashMap<>();
            for (Subscription subscription : group) {
                synchronized (subscription) {
                    if (subscription.initializing || !eligible(subscription)
                            || payload.sequence() <= subscription.lastSnapshotSequence) {
                        continue;
                    }
                    if (subscription.overviewView || !sendListChanges(subscription, payload, changes, updates, removals)) {
                        applySnapshot(subscription, payload);
                    }
                }
            }
        } catch (SnapshotLimitException tooLarge) {
            group.forEach(subscription -> subscription.connection.resync(ResyncReason.SNAPSHOT_LIMIT));
        } catch (RuntimeException failure) {
            projectionFailed(group, failure);
        }
    }

    /** Emit real removals and changed visible projections; replace the page if membership or counts changed. */
    private boolean sendListChanges(Subscription subscription, SnapshotPayload payload, List<RunChangedEvent> changes,
                                    Map<UUID, BoundedSseHub.Frame> updates, Map<UUID, BoundedSseHub.Frame> removals) {
        List<UUID> nextOrder = payload.runs().stream().map(RunProjection::runId).toList();
        boolean pageSame = List.copyOf(subscription.visible).equals(nextOrder);
        for (RunChangedEvent change : changes) {
            if (change.changes().contains(RunChangeKind.REMOVED) && subscription.visible.contains(change.runId())
                    && subscription.revisions.getOrDefault(change.runId(), -1L) < change.revision()) {
                var frame = removals.computeIfAbsent(change.runId(), ignored -> hub.frame("run.removed",
                        new Removed(1, change.runId(), change.revision())));
                if (!subscription.connection.send(frame, guard(subscription))) {
                    return false;
                }
                subscription.visible.remove(change.runId());
                subscription.revisions.put(change.runId(), change.revision());
            }
        }
        for (RunProjection run : payload.runs()) {
            if (!subscription.visible.contains(run.runId()) || subscription.revisions.getOrDefault(run.runId(), -1L) >= run.revision()) {
                continue;
            }
            Set<RunChangeKind> kinds = changes.stream().filter(change -> change.runId().equals(run.runId()))
                    .findFirst().map(RunChangedEvent::changes).orElse(null);
            var frame = updates.computeIfAbsent(run.runId(), ignored -> hub.frame("run.updated", run.withChanges(kinds)));
            if (!subscription.connection.send(frame, guard(subscription))) {
                return false;
            }
            subscription.revisions.put(run.runId(), run.revision());
        }
        if (pageSame && Objects.equals(subscription.counts, payload.counts())) {
            subscription.lastSnapshotSequence = payload.sequence();
            return true;
        }
        return false;
    }

    private SnapshotPayload snapshot(Subscription subscription) {
        SnapshotKey key = snapshotKey(subscription);
        var own = new CompletableFuture<SnapshotPayload>();
        CompletableFuture<SnapshotPayload> existing = snapshots.putIfAbsent(key, own);
        if (existing != null) {
            try {
                return existing.join();
            } catch (CompletionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) {
                    throw cause;
                }
                throw failure;
            }
        }
        try {
            SnapshotPayload payload = buildSnapshot(subscription);
            own.complete(payload);
            return payload;
        } catch (RuntimeException failure) {
            own.completeExceptionally(failure);
            throw failure;
        } finally {
            snapshots.remove(key, own);
        }
    }

    private SnapshotPayload buildSnapshot(Subscription subscription) {
        UUID snapshotId = UUID.randomUUID();
        long sequence = snapshotSequence.incrementAndGet();
        if (subscription.overviewView) {
            var data = overviewMapper.toOverviewResponse(overview.getOverview(OverviewActors.from(subscription.access.actor())));
            var part = new SnapshotPart(1, snapshotId, 0, true, List.of(), null, null, null, data);
            return new SnapshotPayload(sequence, List.of(hub.frame("run.snapshot", part)), List.of(), null, Map.of());
        }
        var scope = subscription.access.scope();
        var result = query.snapshot(subscription.filter, scope.teamId());
        List<RunProjection> runs = result.runs().stream()
                .filter(row -> scope.allows(row.projection().projectId(), row.teamId()))
                .map(RunEventProjectionQuery.ScopedProjection::projection).toList();
        var revisions = new LinkedHashMap<UUID, Long>();
        for (RunProjection run : runs) {
            revisions.put(run.runId(), run.revision());
        }
        Integer page = subscription.filter.detail() ? null : subscription.filter.page();
        Integer size = subscription.filter.detail() ? null : subscription.filter.size();
        List<BoundedSseHub.Frame> frames = new ArrayList<>();
        int offset = 0;
        int part = 0;
        do {
            int end = Math.min(offset + SNAPSHOT_FRAME_RUNS, runs.size());
            while (true) {
                boolean complete = end == runs.size();
                try {
                    frames.add(hub.frame("run.snapshot", new SnapshotPart(1, snapshotId, part, complete,
                            runs.subList(offset, end), page, size, complete ? result.counts() : null, null)));
                    break;
                } catch (IllegalArgumentException tooLarge) {
                    // Retain the same generation and split a dense frame; one Run must fit the configured frame limit.
                    if (end - offset <= 1) {
                        throw new SnapshotLimitException();
                    }
                    end = offset + (end - offset) / 2;
                }
            }
            offset = end;
            part++;
        } while (offset < runs.size());
        long bytes = frames.stream().mapToLong(BoundedSseHub.Frame::sizeBytes).sum();
        if (frames.size() >= hub.maxPendingFrames() || bytes >= hub.maxPendingBytes()) {
            throw new SnapshotLimitException();
        }
        return new SnapshotPayload(sequence, List.copyOf(frames), runs, result.counts(), Map.copyOf(revisions));
    }

    private boolean applySnapshot(Subscription subscription, SnapshotPayload payload) {
        if (!eligible(subscription)) {
            return false;
        }
        if (payload.sequence() <= subscription.lastSnapshotSequence) {
            return true;
        }
        for (var entry : payload.revisions().entrySet()) {
            if (subscription.revisions.getOrDefault(entry.getKey(), -1L) > entry.getValue()) {
                // A concurrent newer projection won. Resnapshot rather than replacing it with an older page.
                subscription.connection.resync(ResyncReason.PROJECTION_FAILED);
                return false;
            }
        }
        for (var frame : payload.frames()) {
            if (!subscription.connection.send(frame, guard(subscription))) {
                return false;
            }
        }
        subscription.lastSnapshotSequence = payload.sequence();
        subscription.visible.clear();
        payload.runs().forEach(run -> subscription.visible.add(run.runId()));
        subscription.counts = payload.counts();
        subscription.revisions.putAll(payload.revisions());
        if (!subscription.filter.detail()) {
            // List pages are authoritative. Keep only the revisions of the current page; detail streams keep tombstones.
            subscription.revisions.keySet().retainAll(subscription.visible);
        }
        return true;
    }

    private boolean interested(Subscription subscription, RunChangedEvent change) {
        synchronized (subscription) {
            return interestedIn(subscription, change)
                    && subscription.revisions.getOrDefault(change.runId(), -1L) < change.revision();
        }
    }

    private boolean interestedIn(Subscription subscription, RunChangedEvent change) {
        return subscription.visible.contains(change.runId()) || subscription.filter.potentiallyIncludes(change.runId(), change.projectId())
                && subscription.access.scope().allows(change.projectId());
    }

    private boolean generationCurrent(Subscription subscription) {
        RunEventFeed.State state = feed.state();
        return state.ready() && state.generation() == subscription.generation;
    }

    private boolean eligible(Subscription subscription) {
        return !subscription.connection.isClosed() && subscription.access.active() && generationCurrent(subscription);
    }

    private BooleanSupplier guard(Subscription subscription) {
        return () -> subscription.access.active() && generationCurrent(subscription);
    }

    private SnapshotKey snapshotKey(Subscription subscription) {
        var scope = subscription.access.scope();
        return new SnapshotKey(subscription.filter, scope.teamId(), subscription.overviewView ? scope : null, subscription.generation);
    }

    private void projectionFailed(Collection<Subscription> affected, RuntimeException failure) {
        feed.recordProjectionFailure();
        log.warn("Run event projection read failed: {}", failure.getClass().getSimpleName());
        for (Subscription subscription : affected) {
            subscription.connection.resync(ResyncReason.PROJECTION_FAILED);
        }
    }

    private void refreshOverview() {
        Map<SnapshotKey, List<Subscription>> groups = new LinkedHashMap<>();
        for (Subscription subscription : subscriptions.values()) {
            if (!subscription.overviewView || !eligible(subscription)) {
                continue;
            }
            groups.computeIfAbsent(snapshotKey(subscription), ignored -> new ArrayList<>()).add(subscription);
        }
        for (List<Subscription> group : groups.values()) {
            Subscription representative = group.getFirst();
            if (!hub.submitSnapshot(representative.connection, () -> deliverSnapshotGroup(group, List.of()))) {
                for (Subscription subscription : group) {
                    subscription.connection.resync(ResyncReason.SNAPSHOT_LIMIT);
                }
            }
        }
    }

    @Override
    public void close() {
        overviewRefresh.shutdownNow();
        feedSubscription.close();
        subscriptions.values().forEach(subscription -> subscription.connection.close());
        subscriptions.clear();
    }

    private static final class Subscription {
        private final UUID id;
        private final RunProjectionFilter filter;
        private final boolean overviewView;
        private final RunStreamAccess.Handle access;
        private final BoundedSseHub.Connection connection;
        private final long generation;
        private final Map<UUID, RunChangedEvent> pending = new LinkedHashMap<>();
        private final Map<UUID, Long> revisions = new HashMap<>();
        private final Set<UUID> visible = new LinkedHashSet<>();
        private boolean initializing = true;
        private long lastSnapshotSequence;
        private RunEventProjectionQuery.Counts counts;

        private Subscription(UUID id, RunProjectionFilter filter, boolean overviewView, RunStreamAccess.Handle access,
                             BoundedSseHub.Connection connection, long generation) {
            this.id = id;
            this.filter = filter;
            this.overviewView = overviewView;
            this.access = access;
            this.connection = connection;
            this.generation = generation;
        }
    }

    private static final class SnapshotLimitException extends IllegalStateException {
        private SnapshotLimitException() {
            super("Run event snapshot exceeds the connection buffer limits");
        }
    }

    private record SnapshotKey(RunProjectionFilter filter, UUID teamId, RunStreamAccess.Scope overviewScope, long generation) {}
    private record SnapshotPayload(long sequence, List<BoundedSseHub.Frame> frames, List<RunProjection> runs,
                                   RunEventProjectionQuery.Counts counts, Map<UUID, Long> revisions) {}
    private record SnapshotPart(int schemaVersion, UUID snapshotId, int part, boolean complete, List<RunProjection> runs,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Integer page,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Integer size,
                                @JsonInclude(JsonInclude.Include.NON_NULL) RunEventProjectionQuery.Counts counts,
                                @JsonInclude(JsonInclude.Include.NON_NULL) OverviewController.OverviewResponse overview) {}
    private record Removed(int schemaVersion, UUID runId, long revision) {}
}

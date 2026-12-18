package ru.hgd.sdlc.eventstream;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RunEventFeedTest {
    private final UUID project = UUID.randomUUID();

    @Test
    void coalescesPendingWorkByRunAndLatestRevision() throws Exception {
        try (var feed = new RunEventFeed(true, 4, 2)) {
            var marker = UUID.randomUUID();
            var run = UUID.randomUUID();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var batches = new LinkedBlockingQueue<RunEventFeed.Batch>();
            try (var subscription = feed.subscribe(new RunEventFeed.Sink() {
                @Override public void onChanges(RunEventFeed.Batch batch) {
                    if (batch.changes().getFirst().runId().equals(marker)) {
                        entered.countDown();
                        await(release);
                    } else {
                        batches.add(batch);
                    }
                }
                @Override public void onResync(ResyncReason reason, RunEventFeed.State state) {
                    fail("Unexpected resync: " + reason);
                }
            })) {
                feed.accept(change(marker, 1, RunChangeKind.RUN_CHANGED));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                feed.accept(change(run, 1, RunChangeKind.CREATED));
                feed.accept(change(run, 3, RunChangeKind.GATE_CHANGED));
                feed.accept(change(run, 2, RunChangeKind.ATTEMPT_CHANGED));
                assertEquals(1, feed.diagnostics().queuedRunCount());
                release.countDown();
                var batch = batches.poll(2, TimeUnit.SECONDS);
                assertNotNull(batch);
                assertEquals(feed.state().generation(), batch.generation());
                assertEquals(1, batch.changes().size());
                var latest = batch.changes().getFirst();
                assertEquals(3L, latest.revision());
                assertEquals(Set.of(RunChangeKind.CREATED, RunChangeKind.GATE_CHANGED), latest.changes());
                assertEquals(2L, feed.diagnostics().coalesced());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void overflowInvalidatesInflightGenerationAndDeliversResyncWithoutBlockingPublisher() throws Exception {
        try (var feed = new RunEventFeed(true, 2, 1)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var resyncs = new LinkedBlockingQueue<ResyncReason>();
            long originalGeneration = feed.state().generation();
            try (var subscription = feed.subscribe(new RunEventFeed.Sink() {
                @Override public void onChanges(RunEventFeed.Batch batch) {
                    entered.countDown();
                    await(release);
                    assertEquals(originalGeneration, batch.generation());
                }
                @Override public void onResync(ResyncReason reason, RunEventFeed.State state) {
                    resyncs.add(reason);
                }
            })) {
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                assertEquals(0, feed.diagnostics().queuedRunCount());
                assertEquals(1L, feed.diagnostics().overflows());
                assertTrue(feed.state().generation() > originalGeneration);
                release.countDown();
                assertEquals(ResyncReason.QUEUE_OVERFLOW, resyncs.poll(2, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void listenerLossAndProjectionFailureResyncAndSubsequentBatchesContinue() throws Exception {
        try (var feed = new RunEventFeed(false, 4, 2)) {
            var resyncs = new LinkedBlockingQueue<ResyncReason>();
            var batches = new LinkedBlockingQueue<RunEventFeed.Batch>();
            var failProjection = new AtomicBoolean(true);
            try (var subscription = feed.subscribe(new RunEventFeed.Sink() {
                @Override public void onChanges(RunEventFeed.Batch batch) {
                    if (failProjection.getAndSet(false)) {
                        throw new IllegalStateException("test projection failure");
                    }
                    batches.add(batch);
                }
                @Override public void onResync(ResyncReason reason, RunEventFeed.State state) {
                    resyncs.add(reason);
                }
            })) {
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                assertEquals(0, feed.diagnostics().queuedRunCount());
                feed.transportReady();
                assertEquals(ResyncReason.LISTENER_RECONNECTED, resyncs.poll(2, TimeUnit.SECONDS));
                long connected = feed.state().generation();
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                assertEquals(ResyncReason.PROJECTION_FAILED, resyncs.poll(2, TimeUnit.SECONDS));
                assertTrue(feed.state().generation() > connected);
                feed.transportLost();
                assertFalse(feed.state().ready());
                assertEquals(ResyncReason.TRANSPORT_ERROR, resyncs.poll(2, TimeUnit.SECONDS));
                feed.transportReady();
                assertTrue(feed.state().ready());
                assertEquals(ResyncReason.LISTENER_RECONNECTED, resyncs.poll(2, TimeUnit.SECONDS));
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
                var resumed = batches.poll(2, TimeUnit.SECONDS);
                assertNotNull(resumed);
                assertEquals(feed.state().generation(), resumed.generation());
            }
        }
    }

    @Test
    void unobservedFeedDoesNotQueueProjectionWork() {
        try (var feed = new RunEventFeed(true, 1, 1)) {
            for (int i = 0; i < 10; i++) {
                feed.accept(change(UUID.randomUUID(), 1, RunChangeKind.RUN_CHANGED));
            }
            assertEquals(0, feed.diagnostics().queuedRunCount());
            assertEquals(0L, feed.diagnostics().overflows());
        }
    }

    private RunChangedEvent change(UUID run, long version, RunChangeKind kind) {
        return new RunChangedEvent(RunChangedEvent.SCHEMA_VERSION, run, project, version, Set.of(kind), Instant.now());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(3, TimeUnit.SECONDS));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(stopped);
        }
    }
}

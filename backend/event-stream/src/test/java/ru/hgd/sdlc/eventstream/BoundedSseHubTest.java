package ru.hgd.sdlc.eventstream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BoundedSseHubTest {
    private static final java.util.function.BooleanSupplier AUTHORIZED = () -> true;

    @Test
    void stalledSocketNeverBlocksHealthyConnectionOrReleasesUnfinishedTransportPlace() throws Exception {
        var sendEntered = new CountDownLatch(1);
        var releaseSend = new CountDownLatch(1);
        var releaseCloser = new CountDownLatch(1);
        var slow = mock(SseEmitter.class);
        doAnswer(call -> { sendEntered.countDown(); releaseSend.await(5, TimeUnit.SECONDS); return null; })
                .when(slow).send(any(SseEmitter.SseEventBuilder.class));
        doAnswer(call -> { releaseCloser.await(5, TimeUnit.SECONDS); return null; })
                .when(slow).completeWithError(any());
        var messages = new LinkedBlockingQueue<String>();
        var healthy = recording(messages);
        try (var hub = hub(2, 4, Duration.ofMillis(250))) {
            var slowConnection = hub.open(slow);
            var healthyConnection = hub.open(healthy);
            assertTrue(slowConnection.send("run.updated", Map.of("revision", 1), AUTHORIZED));
            assertTrue(sendEntered.await(2, TimeUnit.SECONDS));
            assertTrue(healthyConnection.send("run.updated", Map.of("revision", 2), AUTHORIZED));
            assertNotNull(messages.poll(1, TimeUnit.SECONDS));
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertTrue(slowConnection.isClosed()));
            assertEquals(1L, hub.diagnostics().stalledSends());
            assertEquals(2, hub.diagnostics().reservedSenders());
            assertThrows(RejectedExecutionException.class, () -> hub.open(mock(SseEmitter.class)));
            releaseSend.countDown();
            releaseCloser.countDown();
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertEquals(1, hub.diagnostics().reservedSenders()));
            assertFalse(healthyConnection.isClosed());
            assertTrue(healthyConnection.send("run.updated", Map.of("revision", 3), AUTHORIZED));
            assertNotNull(messages.poll(1, TimeUnit.SECONDS));
        } finally {
            releaseSend.countDown();
            releaseCloser.countDown();
        }
    }

    @Test
    void queueOverflowDropsPendingFramesAndSendsOnlyTerminalResync() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var frames = new LinkedBlockingQueue<String>();
        var emitter = mock(SseEmitter.class);
        var sends = new AtomicInteger();
        doAnswer(call -> {
            if (sends.getAndIncrement() == 0) {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
            }
            frames.add(wire(call.getArgument(0)));
            return null;
        }).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        try (var hub = hub(1, 2, Duration.ofSeconds(10))) {
            var connection = hub.open(emitter);
            assertTrue(connection.send("run.updated", Map.of("revision", 1), AUTHORIZED));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertTrue(connection.send("run.updated", Map.of("revision", 2), AUTHORIZED));
            assertTrue(connection.send("run.updated", Map.of("revision", 3), AUTHORIZED));
            assertFalse(connection.send("run.updated", Map.of("revision", 4), AUTHORIZED));
            assertTrue(connection.isClosed());
            release.countDown();
            assertTrue(frames.poll(2, TimeUnit.SECONDS).contains("\"revision\":1"));
            var resync = frames.poll(2, TimeUnit.SECONDS);
            assertNotNull(resync);
            assertTrue(resync.contains("run.resync-required"));
            assertTrue(resync.contains("QUEUE_OVERFLOW"));
            assertNull(frames.poll(100, TimeUnit.MILLISECONDS));
            assertEquals(1L, hub.diagnostics().queueOverflows());
        } finally {
            release.countDown();
        }
    }

    @Test
    void pendingPayloadIsRevalidatedImmediatelyBeforeSendAndCancellationRunsOnce() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var frames = new LinkedBlockingQueue<String>();
        var emitter = mock(SseEmitter.class);
        var sends = new AtomicInteger();
        doAnswer(call -> {
            if (sends.getAndIncrement() == 0) {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
            }
            frames.add(wire(call.getArgument(0)));
            return null;
        }).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        try (var hub = hub(1, 4, Duration.ofSeconds(10))) {
            var connection = hub.open(emitter);
            var allowed = new AtomicBoolean(true);
            var cancelled = new AtomicInteger();
            connection.onCancel(cancelled::incrementAndGet);
            connection.send("run.updated", Map.of("visible", true), AUTHORIZED);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            connection.send("run.updated", Map.of("revoked", true), allowed::get);
            allowed.set(false);
            release.countDown();
            assertTrue(frames.poll(2, TimeUnit.SECONDS).contains("visible"));
            var resync = frames.poll(2, TimeUnit.SECONDS);
            assertNotNull(resync);
            assertTrue(resync.contains("SCOPE_CHANGED"));
            assertFalse(resync.contains("revoked"));
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertEquals(1, cancelled.get()));
            connection.close();
            connection.onCancel(cancelled::incrementAndGet);
            assertEquals(2, cancelled.get());
            assertNull(frames.poll(100, TimeUnit.MILLISECONDS));
        } finally {
            release.countDown();
        }
    }

    @Test
    void snapshotsHaveBoundedConcurrencyAndSkipClosedConnections() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var skipped = new AtomicInteger();
        try (var hub = hub(2, 4, Duration.ofSeconds(10))) {
            var first = hub.open(mock(SseEmitter.class));
            var second = hub.open(mock(SseEmitter.class));
            assertTrue(hub.submitSnapshot(first, () -> {
                entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertTrue(hub.submitSnapshot(second, skipped::incrementAndGet));
            assertFalse(hub.submitSnapshot(first, () -> fail("queue should reject")));
            second.close();
            release.countDown();
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertEquals(0, hub.diagnostics().queuedSnapshots());
                assertEquals(0, hub.diagnostics().activeSnapshots());
            });
            assertEquals(0, skipped.get());
            assertEquals(1L, hub.diagnostics().rejectedSnapshots());
            assertThrows(IllegalArgumentException.class, () -> hub.frame("run.updated", "x".repeat(5000)));
        } finally {
            release.countDown();
        }
    }

    private static BoundedSseHub hub(int maxConnections, int queueSize, Duration stall) {
        return new BoundedSseHub(new ObjectMapper(), new BoundedSseHub.Limits(maxConnections, queueSize,
                1024, 512, 1, 1, Duration.ofSeconds(20), stall));
    }

    private static SseEmitter recording(LinkedBlockingQueue<String> frames) throws IOException {
        var emitter = mock(SseEmitter.class);
        doAnswer(call -> { frames.add(wire(call.getArgument(0))); return null; })
                .when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        return emitter;
    }

    private static String wire(SseEmitter.SseEventBuilder builder) {
        return builder.build().stream().map(data -> String.valueOf(data.getData())).collect(Collectors.joining());
    }
}

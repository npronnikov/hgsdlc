package ru.hgd.sdlc.eventstream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Bounded, serial delivery per SSE connection. A parked servlet writer never occupies another connection's sender. */
public final class BoundedSseHub implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(BoundedSseHub.class);
    private static final BooleanSupplier ALLOW = () -> true;
    private static final long WATCHDOG_MILLIS = 200;

    public record Limits(int maxConnections, int maxPendingFrames, int maxPendingBytes, int maxFrameBytes,
                         int snapshotThreads, int snapshotQueueCapacity, Duration heartbeat, Duration sendStall) {
        public Limits {
            if (maxConnections < 1 || maxPendingFrames < 1 || maxFrameBytes < 128
                    || maxPendingBytes < maxFrameBytes || snapshotThreads < 1 || snapshotQueueCapacity < 1
                    || heartbeat.isZero() || heartbeat.isNegative() || sendStall.isZero() || sendStall.isNegative()) {
                throw new IllegalArgumentException("Invalid SSE resource limits");
            }
        }
    }

    /** Serialize once per shared projection or snapshot part, then offer the frame to authorized connections. */
    public static final class Frame {
        private final String eventName;
        private final String data;
        private final String comment;
        private final int bytes;

        private Frame(String eventName, String data, String comment, int bytes) {
            this.eventName = eventName;
            this.data = data;
            this.comment = comment;
            this.bytes = bytes;
        }

        private SseEmitter.SseEventBuilder event() {
            if (comment != null) {
                return SseEmitter.event().comment(comment);
            }
            return SseEmitter.event().name(eventName).data(data);
        }

        public int sizeBytes() {
            return bytes;
        }
    }

    public record Diagnostics(int connections, int reservedSenders, long pendingFrames, long pendingBytes,
                              int queuedSnapshots, int activeSnapshots, long rejectedConnections,
                              long resyncs, long queueOverflows, long stalledSends, long sendFailures,
                              long rejectedSnapshots) {}

    private record Pending(Frame frame, BooleanSupplier authorization, boolean terminal) {}

    private final ObjectMapper objectMapper;
    private final Limits limits;
    private final boolean sendRunResyncFrame;
    private final Semaphore places;
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService watchdog;
    private final ThreadPoolExecutor snapshots;
    private final Map<ResyncReason, Frame> resyncFrames = new EnumMap<>(ResyncReason.class);
    private final AtomicLong rejectedConnections = new AtomicLong();
    private final AtomicLong resyncs = new AtomicLong();
    private final AtomicLong queueOverflows = new AtomicLong();
    private final AtomicLong stalledSends = new AtomicLong();
    private final AtomicLong sendFailures = new AtomicLong();
    private final AtomicLong rejectedSnapshots = new AtomicLong();
    private final AtomicLong connectionIds = new AtomicLong();
    private volatile boolean closed;

    public BoundedSseHub(ObjectMapper objectMapper, Limits limits) {
        this(objectMapper, limits, true);
    }

    public BoundedSseHub(ObjectMapper objectMapper, Limits limits, boolean sendRunResyncFrame) {
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.limits = Objects.requireNonNull(limits);
        this.sendRunResyncFrame = sendRunResyncFrame;
        places = new Semaphore(limits.maxConnections());
        if (sendRunResyncFrame) {
            for (var reason : ResyncReason.values()) {
                resyncFrames.put(reason, frame("run.resync-required", Map.of("schemaVersion", 1, "reason", reason.name())));
            }
        }
        snapshots = new ThreadPoolExecutor(limits.snapshotThreads(), limits.snapshotThreads(), 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(limits.snapshotQueueCapacity()),
                Thread.ofPlatform().daemon().name("run-sse-snapshot-", 0).factory());
        watchdog = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("run-sse-watchdog-", 0).factory());
        watchdog.scheduleWithFixedDelay(this::checkStalls, WATCHDOG_MILLIS, WATCHDOG_MILLIS, TimeUnit.MILLISECONDS);
    }

    public Frame frame(String eventName, Object payload) {
        try {
            return jsonFrame(eventName, objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to encode SSE frame", failure);
        }
    }

    public int maxPendingBytes() {
        return limits.maxPendingBytes();
    }

    public int maxPendingFrames() {
        return limits.maxPendingFrames();
    }

    public Frame jsonFrame(String eventName, String json) {
        if (eventName == null || !eventName.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("Invalid SSE event name");
        }
        int bytes = Math.addExact(Objects.requireNonNull(json).getBytes(StandardCharsets.UTF_8).length,
                eventName.length());
        if (bytes > limits.maxFrameBytes()) {
            throw new IllegalArgumentException("SSE frame exceeds its byte limit");
        }
        return new Frame(eventName, json, null, bytes);
    }

    public Frame comment(String text) {
        int bytes = Objects.requireNonNull(text).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > limits.maxFrameBytes() || text.contains("\n") || text.contains("\r")) {
            throw new IllegalArgumentException("Invalid SSE comment");
        }
        return new Frame(null, null, text, bytes);
    }

    public Connection open(SseEmitter emitter) {
        Objects.requireNonNull(emitter);
        synchronized (this) {
            if (closed || !places.tryAcquire()) {
                rejectedConnections.incrementAndGet();
                throw new RejectedExecutionException("SSE connection capacity reached");
            }
            var connection = new Connection(emitter);
            connections.add(connection);
            emitter.onCompletion(connection::emitterDone);
            emitter.onError(failure -> connection.emitterDone());
            emitter.onTimeout(connection::emitterDone);
            connection.start();
            return connection;
        }
    }

    /** Registers at most a fixed number of initial read tasks and never queues a task for a closed connection. */
    public boolean submitSnapshot(Connection connection, Runnable snapshot) {
        Objects.requireNonNull(connection);
        Objects.requireNonNull(snapshot);
        if (closed || connection.isClosed()) {
            return false;
        }
        try {
            snapshots.execute(() -> {
                if (!connection.isClosed()) {
                    try {
                        snapshot.run();
                    } catch (RuntimeException failure) {
                        log.warn("Run SSE snapshot failed", failure);
                        connection.resync(ResyncReason.PROJECTION_FAILED);
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            rejectedSnapshots.incrementAndGet();
            return false;
        }
    }

    private void checkStalls() {
        long now = System.nanoTime();
        for (var connection : connections) {
            long deadline = connection.writeDeadline;
            if (deadline != 0 && now - deadline >= 0
                    && connection.disconnect(new AsyncRequestTimeoutException(), true, deadline)) {
                stalledSends.incrementAndGet();
                log.warn("Run SSE send stalled beyond its deadline; connection detached");
            }
        }
    }

    public Diagnostics diagnostics() {
        long frames = 0;
        long bytes = 0;
        for (var connection : connections) {
            synchronized (connection) {
                frames += connection.pending.size();
                bytes += connection.pendingBytes;
            }
        }
        return new Diagnostics(connections.size(), limits.maxConnections() - places.availablePermits(), frames, bytes,
                snapshots.getQueue().size(), snapshots.getActiveCount(), rejectedConnections.get(), resyncs.get(),
                queueOverflows.get(), stalledSends.get(), sendFailures.get(), rejectedSnapshots.get());
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        watchdog.shutdownNow();
        snapshots.shutdownNow();
        connections.forEach(Connection::close);
    }

    public final class Connection implements AutoCloseable {
        private final SseEmitter emitter;
        private final long id = connectionIds.incrementAndGet();
        private final ArrayDeque<Pending> pending = new ArrayDeque<>();
        private final List<Runnable> cancellations = new ArrayList<>();
        private final Thread writer;
        private int pendingBytes;
        private boolean accepting = true;
        private boolean detached;
        private boolean writerDone;
        private boolean closerStarted;
        private boolean closerDone;
        private boolean released;
        private long heartbeatAt = System.nanoTime() + limits.heartbeat().toNanos();
        private volatile long writeDeadline;

        private Connection(SseEmitter emitter) {
            this.emitter = emitter;
            writer = Thread.ofPlatform().daemon().name("run-sse-writer-" + id).unstarted(this::drain);
        }

        private void start() {
            writer.start();
        }

        public synchronized boolean isClosed() {
            return !accepting;
        }

        public boolean send(String eventName, Object payload, BooleanSupplier authorization) {
            return send(frame(eventName, payload), authorization);
        }

        public synchronized boolean send(Frame frame, BooleanSupplier authorization) {
            Objects.requireNonNull(frame);
            Objects.requireNonNull(authorization);
            if (!accepting) {
                return false;
            }
            if (frame.bytes > limits.maxFrameBytes() || pending.size() >= limits.maxPendingFrames()
                    || frame.bytes > limits.maxPendingBytes() - pendingBytes) {
                queueOverflows.incrementAndGet();
                resync(ResyncReason.QUEUE_OVERFLOW);
                return false;
            }
            pending.addLast(new Pending(frame, authorization, false));
            pendingBytes += frame.bytes;
            notifyAll();
            return true;
        }

        /** Drops all unsent frames before the terminal resync frame. No socket operation occurs here. */
        public synchronized void resync(ResyncReason reason) {
            Objects.requireNonNull(reason);
            if (!accepting) {
                return;
            }
            if (!sendRunResyncFrame) {
                resyncs.incrementAndGet();
                disconnect(null, true);
                return;
            }
            accepting = false;
            pending.clear();
            Frame frame = resyncFrames.get(reason);
            pending.add(new Pending(frame, ALLOW, true));
            pendingBytes = frame.bytes;
            resyncs.incrementAndGet();
            notifyAll();
        }

        public void onCancel(Runnable cancellation) {
            Objects.requireNonNull(cancellation);
            synchronized (this) {
                if (!detached) {
                    cancellations.add(cancellation);
                    return;
                }
            }
            cancel(cancellation);
        }

        private void drain() {
            try {
                while (true) {
                    Pending next = awaitFrame();
                    if (next == null) {
                        break;
                    }
                    if (!next.authorization().getAsBoolean()) {
                        resync(ResyncReason.SCOPE_CHANGED);
                        continue;
                    }
                    synchronized (this) {
                        if (detached || !next.terminal() && !accepting) {
                            continue;
                        }
                        // This frame is now in flight. A resync can invalidate every queued
                        // frame, but cannot retract bytes already passed to the servlet.
                        writeDeadline = System.nanoTime() + limits.sendStall().toNanos();
                    }
                    try {
                        emitter.send(next.frame().event());
                    } finally {
                        writeDeadline = 0;
                    }
                    heartbeatAt = System.nanoTime() + limits.heartbeat().toNanos();
                    if (next.terminal()) {
                        disconnect(null, true);
                        break;
                    }
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                disconnect(stopped, true);
            } catch (IOException | RuntimeException failure) {
                sendFailures.incrementAndGet();
                disconnect(failure, true);
            } finally {
                disconnect(null, false);
                synchronized (this) {
                    writerDone = true;
                    releaseIfFinished();
                }
            }
        }

        private synchronized Pending awaitFrame() throws InterruptedException {
            while (!detached && pending.isEmpty()) {
                long remaining = heartbeatAt - System.nanoTime();
                if (remaining <= 0) {
                    return new Pending(new Frame(null, null, "ping", 0), ALLOW, false);
                }
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            if (detached) {
                return null;
            }
            Pending next = pending.removeFirst();
            pendingBytes -= next.frame().bytes;
            return next;
        }

        private void emitterDone() {
            disconnect(null, false);
        }

        @Override
        public void close() {
            disconnect(null, true);
        }

        private boolean disconnect(Throwable failure, boolean completeEmitter) {
            return disconnect(failure, completeEmitter, 0);
        }

        private boolean disconnect(Throwable failure, boolean completeEmitter, long expectedDeadline) {
            List<Runnable> cleanup;
            boolean runCloser;
            synchronized (this) {
                if (detached || expectedDeadline != 0 && writeDeadline != expectedDeadline) {
                    return false;
                }
                detached = true;
                accepting = false;
                pending.clear();
                pendingBytes = 0;
                cleanup = List.copyOf(cancellations);
                cancellations.clear();
                runCloser = completeEmitter || !cleanup.isEmpty();
                closerStarted = runCloser;
                notifyAll();
            }
            connections.remove(this);
            if (runCloser) {
                // The servlet emitter can still be inside a blocked send. Completion runs
                // separately so its monitor does not stall the watchdog or other connections.
                Thread.ofPlatform().daemon().name("run-sse-closer-" + id).start(() -> {
                    try {
                        cleanup.forEach(this::cancel);
                        if (completeEmitter) {
                            if (failure == null) {
                                emitter.complete();
                            } else {
                                emitter.completeWithError(failure);
                            }
                        }
                    } catch (RuntimeException ignored) {
                        log.debug("Run SSE completion failed ({})", ignored.getClass().getSimpleName());
                    } finally {
                        synchronized (Connection.this) {
                            closerDone = true;
                            releaseIfFinished();
                        }
                    }
                });
            }
            return true;
        }

        /** A wedged socket retains its place until both actual transport threads have exited. */
        private void releaseIfFinished() {
            if (!released && writerDone && (!closerStarted || closerDone)) {
                released = true;
                places.release();
            }
        }

        private void cancel(Runnable cancellation) {
            try {
                cancellation.run();
            } catch (RuntimeException failure) {
                log.warn("Run SSE cancellation callback failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}

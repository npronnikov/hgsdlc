package ru.hgd.sdlc.eventstream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** A dedicated physical PostgreSQL connection per API replica. LISTEN registrations never enter the application pool. */
public final class PostgresNotificationReceiver implements SmartLifecycle, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PostgresNotificationReceiver.class);
    private static final int MAX_NOTIFY_BYTES = 8000;
    private static final long INITIAL_RETRY_MILLIS = 100;
    private static final long MAX_RETRY_MILLIS = 5000;

    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    public record Diagnostics(boolean connected, long connections, long disconnects, long notifications,
                              long malformed, double notificationQueueUsage) {}

    /** Дополнительный канал приёмника: уведомления уходят слушателю, а вставшая подписка — повод перечитать состояние. */
    public interface ChannelListener {
        void onNotification(String payload);

        /**
         * Подписка на канал встала или восстановилась после разрыва. Вызывается после LISTEN: состояние
         * читают вслед за ней, иначе изменение между чтением и подпиской остаётся незамеченным.
         */
        default void onSubscribed() {
        }
    }

    private final ConnectionFactory connectionFactory;
    private final ObjectMapper objectMapper;
    private final RunEventFeed runs;
    private final AssistantNotificationFeed assistant;
    private final boolean enabled;
    private final int pollMillis;
    private final int networkTimeoutMillis;
    private final long monitorNanos;
    private final double queueWarningThreshold;
    /** Каналы, чьи уведомления приёмник не разбирает: их получают слушатели. Задаются до start(). */
    private final Map<String, ChannelListener> listenedChannels = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<Connection> activeConnection = new AtomicReference<>();
    private final AtomicLong connections = new AtomicLong();
    private final AtomicLong disconnects = new AtomicLong();
    private final AtomicLong notifications = new AtomicLong();
    private final AtomicLong malformed = new AtomicLong();
    private volatile boolean connected;
    private volatile double notificationQueueUsage = Double.NaN;
    private volatile Thread listener;

    public PostgresNotificationReceiver(ConnectionFactory connectionFactory, ObjectMapper objectMapper,
            RunEventFeed runs, AssistantNotificationFeed assistant, boolean enabled, int pollMillis,
            int networkTimeoutMillis, Duration monitorInterval, double queueWarningThreshold) {
        if (pollMillis < 1 || networkTimeoutMillis < pollMillis || monitorInterval.isNegative()
                || monitorInterval.isZero() || !Double.isFinite(queueWarningThreshold)
                || queueWarningThreshold <= 0 || queueWarningThreshold > 1) {
            throw new IllegalArgumentException("Invalid PostgreSQL notification receiver settings");
        }
        this.connectionFactory = connectionFactory;
        this.objectMapper = objectMapper;
        this.runs = runs;
        this.assistant = assistant;
        this.enabled = enabled;
        this.pollMillis = pollMillis;
        this.networkTimeoutMillis = networkTimeoutMillis;
        this.monitorNanos = monitorInterval.toNanos();
        this.queueWarningThreshold = queueWarningThreshold;
    }

    /** Дополнительный канал: приёмник слушает его, а уведомления передаёт слушателю — сам их не разбирает. */
    public void addChannel(String channel, ChannelListener listener) {
        listenedChannels.put(channel, listener);
    }

    @Override
    public void start() {
        if (enabled && running.compareAndSet(false, true)) {
            listener = Thread.ofPlatform().daemon().name("postgres-event-listener").start(this::listen);
        }
    }

    private void listen() {
        long retryMillis = INITIAL_RETRY_MILLIS;
        while (running.get()) {
            Connection connection = null;
            try {
                connection = connectionFactory.open();
                activeConnection.set(connection);
                if (!running.get()) {
                    break;
                }
                connection.setAutoCommit(true);
                connection.setNetworkTimeout(Runnable::run, networkTimeoutMillis);
                PGConnection pg = connection.unwrap(PGConnection.class);
                try (var statement = connection.createStatement()) {
                    statement.execute("LISTEN " + RunChangedEvent.CHANNEL);
                    statement.execute("LISTEN " + AssistantChangedEvent.CHANNEL);
                    for (String channel : listenedChannels.keySet()) {
                        statement.execute("LISTEN " + channel);
                    }
                }
                connected = true;
                connections.incrementAndGet();
                runs.transportReady();
                assistant.invalidate();
                listenedChannels.values().forEach(this::subscribed);
                retryMillis = INITIAL_RETRY_MILLIS;
                log.info("PostgreSQL event listener registered its channels");
                long nextMonitor = System.nanoTime();
                boolean warning = false;
                while (running.get()) {
                    PGNotification[] events = pg.getNotifications(pollMillis);
                    if (events != null) {
                        for (var event : events) {
                            dispatch(event);
                        }
                    }
                    long now = System.nanoTime();
                    if (now - nextMonitor >= 0) {
                        warning = monitor(connection, warning);
                        nextMonitor = now + monitorNanos;
                    }
                }
            } catch (SQLException | RuntimeException failure) {
                if (running.get()) {
                    String sqlState = failure instanceof SQLException sql ? sql.getSQLState() : "n/a";
                    log.warn("PostgreSQL event listener lost connection ({}; SQLState={})", failure.getClass().getSimpleName(), sqlState);
                }
            } finally {
                if (connected) {
                    connected = false;
                    notificationQueueUsage = Double.NaN;
                    disconnects.incrementAndGet();
                    runs.transportLost();
                    assistant.invalidate();
                }
                activeConnection.compareAndSet(connection, null);
                if (connection != null) {
                    try {
                        connection.close();
                    } catch (SQLException ignored) {
                        log.debug("PostgreSQL listener connection already unavailable");
                    }
                }
            }
            if (running.get()) {
                long jitter = ThreadLocalRandom.current().nextLong(Math.max(1, retryMillis / 2));
                try {
                    Thread.sleep(retryMillis + jitter);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    break;
                }
                retryMillis = Math.min(MAX_RETRY_MILLIS, retryMillis * 2);
            }
        }
    }

    private boolean monitor(Connection connection, boolean warned) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT pg_notification_queue_usage()")) {
            if (!rows.next()) {
                throw new SQLException("PostgreSQL notification queue usage unavailable");
            }
            notificationQueueUsage = rows.getDouble(1);
        }
        boolean high = notificationQueueUsage >= queueWarningThreshold;
        if (high && !warned) {
            log.warn("PostgreSQL notification queue usage {} reached threshold {}", notificationQueueUsage, queueWarningThreshold);
        } else if (warned && !high) {
            log.info("PostgreSQL notification queue usage returned below threshold");
        }
        return high;
    }

    /** Слушатель дополнительного канала узнаёт о подписке; его сбой не рвёт подключение приёмника. */
    private void subscribed(ChannelListener listener) {
        try {
            listener.onSubscribed();
        } catch (RuntimeException failure) {
            log.warn("PostgreSQL event listener subscriber failed after LISTEN ({})", failure.getClass().getSimpleName());
        }
    }

    private void dispatch(PGNotification notification) {
        notifications.incrementAndGet();
        String channel = notification.getName();
        try {
            String payload = notification.getParameter();
            if (payload == null || payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length >= MAX_NOTIFY_BYTES) {
                throw new IllegalArgumentException("Notification payload is absent or exceeds the supported limit");
            }
            ChannelListener listener = listenedChannels.get(channel);
            if (listener != null) {
                // уведомление чужого канала — не сбой транспорта: ленты Run и Assistant пересинхронизировать не нужно
                try {
                    listener.onNotification(payload);
                } catch (RuntimeException failure) {
                    log.warn("PostgreSQL event listener subscriber rejected a notification ({})", failure.getClass().getSimpleName());
                }
                return;
            }
            if (RunChangedEvent.CHANNEL.equals(channel)) {
                var event = objectMapper.readValue(payload, RunChangedEvent.class);
                if (event.schemaVersion() != RunChangedEvent.SCHEMA_VERSION || event.runId() == null
                        || event.projectId() == null || event.revision() < 0 || event.occurredAt() == null
                        || event.changes() == null || event.changes().isEmpty()) {
                    throw new IllegalArgumentException("Invalid Run notification identity/version");
                }
                runs.accept(event);
            } else if (AssistantChangedEvent.CHANNEL.equals(channel)) {
                var event = objectMapper.readValue(payload, AssistantChangedEvent.class);
                if (event.schemaVersion() != AssistantChangedEvent.SCHEMA_VERSION || event.ownerUserId() == null
                        || event.proposalId() == null || event.type() == null) {
                    throw new IllegalArgumentException("Invalid Assistant notification identity/version");
                }
                assistant.accept(event);
            } else {
                throw new IllegalArgumentException("Unexpected notification channel");
            }
        } catch (JsonProcessingException | RuntimeException invalid) {
            malformed.incrementAndGet();
            log.warn("PostgreSQL event notification rejected ({})", invalid.getClass().getSimpleName());
            if (!AssistantChangedEvent.CHANNEL.equals(channel)) {
                runs.invalidate(ResyncReason.TRANSPORT_ERROR);
            }
            if (!RunChangedEvent.CHANNEL.equals(channel)) {
                assistant.invalidate();
            }
        }
    }

    public Diagnostics diagnostics() {
        return new Diagnostics(connected, connections.get(), disconnects.get(), notifications.get(), malformed.get(),
                notificationQueueUsage);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return enabled;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        var connection = activeConnection.get();
        if (connection != null) {
            try {
                connection.abort(Runnable::run);
            } catch (SQLException ignored) {
                log.debug("PostgreSQL listener connection already unavailable during shutdown");
            }
        }
        var thread = listener;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
            boolean interrupted = Thread.interrupted();
            try {
                thread.join(networkTimeoutMillis);
            } catch (InterruptedException stopped) {
                interrupted = true;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Override
    public void close() {
        stop();
    }
}

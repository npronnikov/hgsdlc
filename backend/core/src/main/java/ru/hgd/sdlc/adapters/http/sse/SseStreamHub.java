package ru.hgd.sdlc.adapters.http.sse;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Общая SSE-механика REST-контроллеров (assistant events, app-logs): единственный
 * поток-писатель на хаб (в сокет пишет только он — подписчики лишь ставят задачи),
 * heartbeat, stall-watchdog на своём потоке, идемпотентный close и компенсирующие
 * регистрации на гонку «close обогнал attach». Один экземпляр на контроллер:
 * writer-потоки не смешиваются между эндпоинтами.
 *
 * <p>SseEmitter.send — блокирующая запись без send-таймаута, а писатель один на всех
 * клиентов хаба. Zero-window клиент паркует его навсегда, и встают ВСЕ стримы хаба
 * (wf_68069663 #7). Watchdog ограничивает каждый send дедлайном и форсит закрытие;
 * живёт на своём потоке — на писателе он был бы голоден ровно тогда, когда нужен
 * (завис именно писатель).
 *
 * <p>Хаб — синглтон по имени: один writer-поток на эндпоинт на JVM (в приложении и в
 * тестовом JVM это и раньше была статика контроллера), изоляция стримов между
 * эндпоинтами сохраняется.
 */
@Slf4j
public final class SseStreamHub {

    private static final ConcurrentMap<String, SseStreamHub> BY_NAME = new ConcurrentHashMap<>();

    /** Общий хаб по имени: контроллеры зовут с константой своего префикса потоков. */
    public static SseStreamHub named(String name) {
        return BY_NAME.computeIfAbsent(name, SseStreamHub::new);
    }

    public static ResponseEntity<SseEmitter> response(SseEmitter emitter) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    public static final long HEARTBEAT_MILLIS = 10_000L;
    /** Один блокирующий send держит поток-писатель не дольше этого. */
    static final long DEFAULT_SEND_STALL_TIMEOUT_MILLIS = 30_000L;
    /** Тик watchdog'а: короткий, чтобы тестовый дедлайн срабатывал быстро. */
    static final long SEND_STALL_WATCHDOG_PERIOD_MILLIS = 200L;

    private final String name;
    private final ScheduledExecutorService writer;
    private final ScheduledExecutorService stallWatchdog;

    /** Инъектится тестами (рефлексией): дедлайн одного send до force-complete. */
    private volatile long sendStallTimeoutMillis = DEFAULT_SEND_STALL_TIMEOUT_MILLIS;

    /** Живые стримы с (опционально) идущей записью; дедлайн 0 == записи нет. */
    private final ConcurrentMap<SseEmitter, Connection> connections = new ConcurrentHashMap<>();

    private SseStreamHub(String name) {
        this.name = name;
        this.writer = singleDaemonExecutor(name + "-sse-writer");
        this.stallWatchdog = singleDaemonExecutor(name + "-sse-watchdog");
        stallWatchdog.scheduleAtFixedRate(this::failSendsStalledPastDeadline,
                SEND_STALL_WATCHDOG_PERIOD_MILLIS, SEND_STALL_WATCHDOG_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    }

    private static ScheduledExecutorService singleDaemonExecutor(String threadName) {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Регистрирует один живой стрим: heartbeat, учёт watchdog'ом и cleanup-колбэки.
     * Каждый терминальный путь (ошибка send, error/timeout/completion эмиттера,
     * force-close watchdog'а) сходится в {@link #close(Connection)} ровно один раз.
     */
    public Connection open(SseEmitter emitter) {
        Connection connection = new Connection(emitter);
        connections.put(emitter, connection);
        connection.attachHeartbeat(writer.scheduleAtFixedRate(
                () -> write(connection, SseEmitter.event().comment("ping")),
                HEARTBEAT_MILLIS, HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS));
        emitter.onCompletion(() -> close(connection));
        emitter.onError(ex -> close(connection));
        emitter.onTimeout(() -> close(connection));
        return connection;
    }

    /** Задача на поток-писатель (единственный, кому разрешено трогать сокет). */
    public void execute(Runnable task) {
        writer.execute(task);
    }

    /** Периодическая задача на поток-писатель; снятие — через {@link Connection#onCancel}. */
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long periodMillis) {
        return writer.scheduleAtFixedRate(task, periodMillis, periodMillis, TimeUnit.MILLISECONDS);
    }

    public void write(Connection connection, SseEmitter.SseEventBuilder frame) {
        connection.writeStarted(sendStallTimeoutMillis); // взводим дедлайн ДО блокирующего send
        try {
            connection.emitter.send(frame);
        } catch (IOException | IllegalStateException ex) {
            // мёртвый сокет или уже завершённый emitter — оба кончают стрим;
            // сначала отсоединяемся, чтобы cleanup не зависел от колбэков контейнера
            abort(connection, ex);
        } finally {
            connection.writeFinished();
        }
    }

    /** Терминальный отказ стрима: идемпотентный cleanup + закрытие эмиттера ошибкой. */
    public void abort(Connection connection, Throwable ex) {
        close(connection);
        try {
            connection.emitter.completeWithError(ex);
        } catch (RuntimeException completeEx) {
            log.debug("{} sse: complete-after-failure failed: {}", name, completeEx.toString());
        }
    }

    /** Идемпотентный терминальный cleanup: heartbeat и зарегистрированные ресурсы сняты, стрим вычтен. */
    public void close(Connection connection) {
        detach(connection);
    }

    private boolean detach(Connection connection) {
        if (!connection.closed.compareAndSet(false, true)) {
            return false;
        }
        connections.remove(connection.emitter, connection);
        connection.cancelAttached();
        return true;
    }

    /** A notification gap requires clients to reconnect and reload their existing snapshot. */
    public void disconnect(Connection connection) {
        if (detach(connection)) {
            forceComplete(connection.emitter);
        }
    }

    private void failSendsStalledPastDeadline() {
        long now = System.currentTimeMillis();
        for (Connection connection : connections.values()) {
            if (!connection.stalledPast(now)) {
                continue;
            }
            log.warn("{} sse: send stalled over {} ms, force-completing the connection",
                    name, sendStallTimeoutMillis);
            // Отсоединяемся в самом потоке watchdog'а: снятие heartbeat/ресурсов эмиттер
            // не трогают, watchdog не зависнет на мониторе send.
            if (detach(connection)) {
                forceComplete(connection.emitter);
            }
        }
    }

    // ResponseBodyEmitter.send/complete синхронизированы: пока писатель сидит в
    // заблокированном send, он ДЕРЖИТ монитор emitter, и completeWithError из watchdog
    // запарковал бы и его. Форс-завершение — на короткоживущем daemon-потоке: контейнер
    // закрывает ответ, блокированный send падает IOException, писатель разматывает
    // очередь, поток-клоузер выходит.
    private void forceComplete(SseEmitter emitter) {
        Thread closer = new Thread(() -> {
            try {
                emitter.completeWithError(new AsyncRequestTimeoutException());
            } catch (RuntimeException ex) {
                log.debug("{} sse stall force-complete failed: {}", name, ex.toString());
            }
        }, name + "-sse-stall-closer");
        closer.setDaemon(true);
        closer.start();
    }

    /** Один живой SSE-стрим на учёте stall-watchdog'а. */
    public static final class Connection {
        public final SseEmitter emitter;
        private volatile ScheduledFuture<?> heartbeat;
        private final List<Runnable> cancellations = new java.util.ArrayList<>();
        private volatile long writeDeadlineMillis;
        final AtomicBoolean closed = new AtomicBoolean();

        Connection(SseEmitter emitter) {
            this.emitter = emitter;
        }

        /** Компенсирует close(), обогнавший регистрацию heartbeat (см. open). */
        void attachHeartbeat(ScheduledFuture<?> heartbeat) {
            this.heartbeat = heartbeat;
            if (closed.get()) {
                heartbeat.cancel(false);
            }
        }

        /**
         * Регистрирует отменяемый ресурс стрима (poll-тик, отписку от шины);
         * компенсирует close(), обогнавший регистрацию.
         */
        public void onCancel(Runnable cancel) {
            synchronized (this) {
                if (!closed.get()) {
                    cancellations.add(cancel);
                    return;
                }
            }
            cancel.run();
        }

        void cancelAttached() {
            ScheduledFuture<?> hb = heartbeat;
            if (hb != null) {
                hb.cancel(false);
            }
            List<Runnable> attached;
            synchronized (this) {
                attached = List.copyOf(cancellations);
                cancellations.clear();
            }
            attached.forEach(Runnable::run);
        }

        void writeStarted(long timeoutMillis) {
            writeDeadlineMillis = System.currentTimeMillis() + timeoutMillis;
        }

        void writeFinished() {
            writeDeadlineMillis = 0L;
        }

        boolean stalledPast(long now) {
            long deadline = writeDeadlineMillis;
            return deadline > 0L && now > deadline;
        }
    }
}

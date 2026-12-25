package ru.hgd.sdlc.application.useractivity.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.ToDoubleFunction;

/**
 * Метрики журнала действий в Micrometer. Без реестра метрик (роль без Actuator) — без операции.
 * <p>
 * Метки ограничены причиной потери, приёмником и исходом захвата: никаких идентификаторов
 * пользователей, сущностей, запросов и названий действий.
 */
@Component
public class AuditMetrics {

    static final String CAPTURED = "audit_captured_total";
    static final String DROPPED = "audit_dropped_total";
    static final String QUEUE_SIZE = "audit_queue_size";
    static final String QUEUE_CAPACITY = "audit_queue_capacity";
    static final String OLDEST_PENDING_SECONDS = "audit_oldest_pending_seconds";
    static final String SINK_ERRORS = "audit_sink_errors_total";
    static final String RETRIES = "audit_retries_total";
    static final String PERSISTED = "audit_persisted_total";
    static final String DELIVERY_SECONDS = "audit_delivery_seconds";
    static final String CAPTURE_SECONDS = "audit_capture_seconds";
    static final String MISSING_RULE = "audit_missing_rule_total";

    static final String SUCCEEDED = "succeeded";
    static final String FAILED = "failed";
    static final String QUEUE_FULL = "queue_full";
    static final String SHUTDOWN = "shutdown";
    static final String MAPPING_FAILURE = "mapping_failure";
    static final String DELIVERY_EXHAUSTED = "delivery_exhausted";
    /** Событие запроса не дошло до рекордера: перехватчик HTTP не смог собрать его. */
    public static final String HTTP_CAPTURE_FAILED = "http_capture_failed";

    private final MeterRegistry registry;
    /** Счётчики и таймеры регистрируются один раз на сочетание меток; значений меток — конечное множество. */
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, Timer> timers = new ConcurrentHashMap<>();
    private final List<Object> gaugeStates = new CopyOnWriteArrayList<>();

    /** Без реестра метрик: всё остаётся без операции. */
    public AuditMetrics() {
        this((MeterRegistry) null);
    }

    /** Привязан ли реестр метрик: без него все счётчики журнала — пустые операции. */
    public boolean registered() {
        return registry != null;
    }

    @Autowired
    public AuditMetrics(ObjectProvider<MeterRegistry> registry) {
        this(registry.getIfAvailable());
    }

    AuditMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Событие собрано и принято писателем — либо потеряно до очереди. */
    public void captured(boolean succeeded) {
        if (registry == null) {
            return;
        }
        counter(CAPTURED, "outcome", succeeded ? SUCCEEDED : FAILED).increment();
    }

    /** Событие потеряно до хранилища; причина — конечное множество имён, без данных события. */
    public void dropped(String reason) {
        if (registry == null) {
            return;
        }
        counter(DROPPED, "reason", reason).increment();
    }

    void dropped(String reason, int events) {
        if (registry == null) {
            return;
        }
        counter(DROPPED, "reason", reason).increment(events);
    }

    void persisted(String sink, int events) {
        if (registry == null) {
            return;
        }
        counter(PERSISTED, "sink", sink).increment(events);
    }

    void retried(String sink) {
        if (registry == null) {
            return;
        }
        counter(RETRIES, "sink", sink).increment();
    }

    void sinkError(String sink) {
        if (registry == null) {
            return;
        }
        counter(SINK_ERRORS, "sink", sink).increment();
    }

    /** Запрос на изменение, для которого у журнала нет правила захвата. */
    void missingRule() {
        if (registry == null) {
            return;
        }
        counter(MISSING_RULE, null, null).increment();
    }

    /**
     * Записанное событие: задержка доставки — от времени самого события ({@code occurred_at}) до коммита
     * его записи в журнал. Часы узла, записавшего событие, могут отставать — отрицательная задержка не считается.
     */
    void delivered(Instant occurredAt, Instant committedAt) {
        if (registry == null || occurredAt == null || committedAt == null) {
            return;
        }
        timer(DELIVERY_SECONDS).record(Math.max(0, Duration.between(occurredAt, committedAt).toNanos()), TimeUnit.NANOSECONDS);
    }

    /** Сборка события и постановка его в очередь. */
    public void capture(long nanos) {
        if (registry == null) {
            return;
        }
        timer(CAPTURE_SECONDS).record(nanos, TimeUnit.NANOSECONDS);
    }

    /**
     * Очереди писателя — основной буфер, очередь повтора и пришедшие после остановки события: сколько ждёт
     * в каждой и предел каждой. У каждой он свой: заполнение одной очереди с вместимостью другой не сравнить.
     */
    void queue(IntSupplier bufferSize, IntSupplier retrySize, IntSupplier lateSize, IntSupplier capacity,
               LongSupplier oldestPendingSeconds) {
        if (registry == null) {
            return;
        }
        gauge(QUEUE_SIZE, "buffer", bufferSize);
        gauge(QUEUE_SIZE, "retry", retrySize);
        gauge(QUEUE_SIZE, "late", lateSize);
        gauge(QUEUE_CAPACITY, "buffer", capacity);
        gauge(QUEUE_CAPACITY, "retry", capacity);
        gauge(QUEUE_CAPACITY, "late", capacity);
        gauge(OLDEST_PENDING_SECONDS, oldestPendingSeconds, LongSupplier::getAsLong);
    }

    /**
     * Датчик наблюдает за состоянием через слабую ссылку: без сильной состояние собирается сборщиком мусора,
     * и метрика читается как NaN — состояния держит журнал.
     */
    private <T> void gauge(String name, T state, ToDoubleFunction<T> value) {
        gaugeStates.add(state);
        Gauge.builder(name, state, value).register(registry);
    }

    /** Датчик одной очереди писателя: значение — состояние, которое держит журнал. */
    private void gauge(String name, String queue, IntSupplier value) {
        gaugeStates.add(value);
        Gauge.builder(name, value, IntSupplier::getAsInt).tag("queue", queue).register(registry);
    }

    private Counter counter(String name, String tag, String value) {
        return counters.computeIfAbsent(name + '|' + tag + '=' + value, key -> tag == null
                ? Counter.builder(name).register(registry)
                : Counter.builder(name).tag(tag, value).register(registry));
    }

    private Timer timer(String name) {
        return timers.computeIfAbsent(name, key -> Timer.builder(name).register(registry));
    }

}

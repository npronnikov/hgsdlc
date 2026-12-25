package ru.hgd.sdlc.application.useractivity.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityJournal;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Метрики журнала: что сосчитано писателем, рекордером и перехватчиком, и что метки не называют данные события. */
class AuditMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AuditMetrics metrics = new AuditMetrics(registry);

    @AfterEach
    void closeRegistry() {
        registry.close();
    }

    /** Датчики наблюдают за состоянием слабо: после сборки мусора значения очереди остаются числами, а не NaN. */
    @Test
    void queueGaugesSurviveGarbageCollection() {
        int[] queue = {3, 100};
        long[] oldest = {7};
        metrics.queue(() -> queue[0], () -> 0, () -> 0, () -> queue[1], () -> oldest[0]);
        for (int round = 0; round < 3; round++) {
            System.gc();
        }
        assertThat(registry.get("audit_queue_size").tag("queue", "buffer").gauge().value()).isEqualTo(3);
        assertThat(registry.get("audit_queue_size").tag("queue", "retry").gauge().value()).isZero();
        assertThat(registry.get("audit_queue_size").tag("queue", "late").gauge().value()).isZero();
        // у каждой очереди своя вместимость: заполнение одной не сравнивают с вместимостью другой
        assertThat(registry.get("audit_queue_capacity").tag("queue", "buffer").gauge().value()).isEqualTo(100);
        assertThat(registry.get("audit_queue_capacity").tag("queue", "retry").gauge().value()).isEqualTo(100);
        assertThat(registry.get("audit_queue_capacity").tag("queue", "late").gauge().value()).isEqualTo(100);
        assertThat(registry.get("audit_oldest_pending_seconds").gauge().value()).isEqualTo(7);
    }

    /** Писатель: переполнение буфера, очередь с её пределом, отказ приёмника, повтор и записанные события. */
    @Test
    void writerCountsQueueLossRetriesAndDelivery() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        UserActivityEventSink sink = mock(UserActivityEventSink.class);
        org.mockito.Mockito.doAnswer(call -> {
            entered.countDown();
            release.await();
            throw new DataAccessResourceFailureException("down");
        }).doNothing().when(sink).append(any());
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try {
            UserActivityWriter writer = new UserActivityWriter(sink, 100, 500, executor, 50, 5_000);
            writer.metrics(metrics);
            writer.enqueue(event(1));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            // нить писателя занята первым событием: сверх предела буфера события теряются сосчитанными
            for (int i = 2; i <= 301; i++) {
                writer.enqueue(event(i));
            }

            assertThat(count("audit_dropped_total", "reason", "queue_full")).isEqualTo(200);
            assertThat(registry.get("audit_queue_size").tag("queue", "buffer").gauge().value()).isEqualTo(100);
            assertThat(registry.get("audit_queue_capacity").tag("queue", "buffer").gauge().value()).isEqualTo(100);
            assertThat(registry.get("audit_oldest_pending_seconds").gauge().value()).isGreaterThanOrEqualTo(0);

            // приёмник отказал один раз: батч повторён и принят, затем записано всё ждавшее
            release.countDown();
            // очередь пустеет раньше, чем писатель сосчитает задержку по последнему батчу: ждём сам счётчик
            await(() -> writer.pendingCount() == 0
                    && registry.get("audit_delivery_seconds").timer().count() == 101);
            assertThat(registry.get("audit_persisted_total").tag("sink", "jdbc").counter().count()).isEqualTo(101);
            assertThat(registry.get("audit_sink_errors_total").tag("sink", "jdbc").counter().count()).isEqualTo(1);
            assertThat(registry.get("audit_retries_total").tag("sink", "jdbc").counter().count()).isEqualTo(1);
            assertThat(registry.get("audit_delivery_seconds").timer().count()).isEqualTo(101);
            assertThat(registry.get("audit_queue_size").tag("queue", "buffer").gauge().value()).isZero();
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    /** Рекордер: принятое писателем событие и потерянное — с причиной потери; время сборки измерено. */
    @Test
    void recorderCountsCaptureAndLossByReason() {
        UserActivityWriter refusing = mock(UserActivityWriter.class);
        doThrow(new IllegalStateException("stopped")).when(refusing).enqueue(any());
        UserActivityWriter accepting = mock(UserActivityWriter.class);
        UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
        when(settings.isEnabled(any())).thenReturn(true);
        ClockPort clock = mock(ClockPort.class);
        when(clock.now()).thenReturn(Instant.now());
        ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);

        DefaultUserActivityRecorder losing = recorder(settings, requestContext, refusing, clock);
        losing.record(record());
        DefaultUserActivityRecorder working = recorder(settings, requestContext, accepting, clock);
        working.record(record());

        assertThat(registry.get("audit_captured_total").tag("outcome", "failed").counter().count()).isEqualTo(1);
        assertThat(registry.get("audit_captured_total").tag("outcome", "succeeded").counter().count()).isEqualTo(1);
        assertThat(count("audit_dropped_total", "reason", "writer_rejected")).isEqualTo(1);
        assertThat(registry.get("audit_capture_seconds").timer().count()).isEqualTo(2);
    }

    /** Перехватчик: событие, которое он не смог собрать, потеряно с его причиной. */
    @Test
    void interceptorCountsTheEventItFailedToCollect() throws Exception {
        UserActivityRecorder recorder = mock(UserActivityRecorder.class);
        doThrow(new IllegalStateException("recorder is broken")).when(recorder).recordAfterRequest(any());
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new com.fasterxml.jackson.databind.ObjectMapper());
        ServletRequestContextAdapter contextAdapter = new ServletRequestContextAdapter(properties);
        UserActivityHttpInterceptor interceptor = new UserActivityHttpInterceptor(recorder, sanitizer, properties,
                contextAdapter, new AccessDeniedRecorder(recorder, sanitizer, contextAdapter));
        ReflectionTestUtils.setField(interceptor, "metrics", metrics);
        // актёра перехватчик берёт из контекста безопасности при preHandle — как в бою
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                User.builder().username("alice").displayName("Alice").build(), null, List.of()));
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/projects");
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects");
            HandlerMethod handler = new HandlerMethod(new Command(), Command.class.getMethod("create"));
            interceptor.preHandle(request, new MockHttpServletResponse(), handler);
            UserActivityHttpInterceptor.HANDLER_REACHED.preHandle(request, new MockHttpServletResponse(), handler);
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setStatus(201);

            interceptor.afterCompletion(request, response, handler, null);
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(registry.get("audit_captured_total").tag("outcome", "failed").counter().count()).isEqualTo(1);
        assertThat(count("audit_dropped_total", "reason", "http_capture_failed")).isEqualTo(1);
    }

    /** Без реестра метрик журнал работает, а счётчиков нет; метки — только причина, приёмник и исход. */
    @Test
    void labelsNameNeitherActorsNorEntities() throws Exception {
        new AuditMetrics().captured(true);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try {
            UserActivityWriter writer = new UserActivityWriter(mock(UserActivityEventSink.class), 100, 500, executor, 50, 5_000);
            writer.metrics(metrics);
            writer.enqueue(event(1));
            await(() -> writer.pendingCount() == 0);
        } finally {
            executor.shutdownNow();
        }

        assertThat(registry.getMeters()).isNotEmpty().allSatisfy(meter -> {
            // queue — имя очереди писателя (buffer, retry, late), одна из трёх, без данных событий
            assertThat(meter.getId().getTags()).extracting(tag -> tag.getKey())
                    .isSubsetOf("reason", "sink", "outcome", "queue");
            assertThat(meter.getId().getTags()).extracting(tag -> tag.getValue())
                    .doesNotContain("alice", "secret-entity");
        });
    }

    private DefaultUserActivityRecorder recorder(UserActivitySettingsCache settings, ActivityRequestContextPort context,
                                                 UserActivityWriter writer, ClockPort clock) {
        DefaultUserActivityRecorder recorder = new DefaultUserActivityRecorder(settings,
                new DefaultActivityDetailsSanitizer(new com.fasterxml.jackson.databind.ObjectMapper()), context,
                writer, clock, new AuditUserActivityProperties());
        recorder.metrics = metrics;
        return recorder;
    }

    private static UserActivityRecord record() {
        return UserActivityRecord.builder().type(UserActivityType.USER_MUTATION).action("projects.create")
                .userId("alice").entityType("project").entityId("secret-entity").build();
    }

    private static UserActivityEventEntity event(int number) {
        return UserActivityEventEntity.builder().id(new UUID(0, number)).occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("alice").eventType(UserActivityType.USER_MUTATION).action("test.action")
                .entityType("project").entityId("secret-entity").result(ActivityResult.SUCCESS).build();
    }

    private double count(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).counter().count();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !condition.getAsBoolean()) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).as("condition within 5 seconds").isTrue();
    }

    @ActivityJournal
    static class Command {

        public void create() {
        }
    }
}

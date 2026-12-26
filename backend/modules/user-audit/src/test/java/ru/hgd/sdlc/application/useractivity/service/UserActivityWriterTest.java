package ru.hgd.sdlc.application.useractivity.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityWriterTest {

    private final RecordingSink sink = new RecordingSink();
    private ScheduledExecutorService executor;
    private UserActivityWriter writer;
    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    void eventsAccumulatedWhileTheThreadIsBusyAreWrittenAsOneBatch() throws Exception {
        writer = writer(500);
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        writer.enqueue(event(3));
        release.countDown();

        sink.awaitDelivered(1);
        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId)
                .containsExactly("user-1", "user-2", "user-3");
        assertThat(writer.failedCount()).isZero();
    }

    /**
     * Восстановление не ждёт конца паузы: паза выросла до 2,4 с, а событие, пришедшее после отказа,
     * проверяет хранилище в ближайший tick — иначе всё новое ждало бы минуту за одним батчем.
     */
    @Test
    void anEventArrivingAfterAFailureProbesTheStoreBeforeThePauseEnds() throws Exception {
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 300, 200);
        sink.down = true;
        writer.enqueue(event(1));
        // три отказа: пазы 600, 1200 и 2400 мс
        awaitCondition(() -> sink.attempts.get() >= 3);
        Thread.sleep(350);
        sink.down = false;
        long started = System.nanoTime();

        writer.enqueue(event(2));

        // сначала дописывается ждавший батч, следом — новое событие
        awaitCondition(() -> sink.delivered.stream().mapToInt(List::size).sum() == 2);
        assertThat(System.nanoTime() - started).isLessThan(TimeUnit.MILLISECONDS.toNanos(2_400));
        assertThat(sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::id))
                .containsExactly(event(1).getId(), event(2).getId());
    }

    @Test
    void failedBatchIsRetriedUntilTheStoreAcceptsItAndCountedOnce() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(2);
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        release.countDown();

        sink.awaitDelivered(1);
        assertThat(sink.delivered.get(0)).hasSize(2);
        assertThat(sink.attempts.get()).isGreaterThanOrEqualTo(3);
        // «не записано с первого раза»: повторы счётчик не накручивают
        assertThat(writer.failedCount()).isEqualTo(2);
    }

    @Test
    void recoveryIsReportedOnceWithDelayedEvents() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(1);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        release.countDown();

        sink.awaitDelivered(1);
        awaitCondition(() -> reports.size() == 1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.failedBatches()).isEqualTo(1);
        assertThat(report.delayedEvents()).isEqualTo(2);
        assertThat(report.lostEvents()).isZero();
        assertThat(report.lastError()).isEqualTo("store down");
    }

    /**
     * Хранилище не принимает: сто событий ждут повтора, ещё сто занимают буфер записи, а всё, что сверх,
     * теряется в нити вызова ({@code queue_full}) и входит в итог серии наравне с прочей потерей.
     */
    @Test
    void eventsBeyondTheBuffersAreLostOnTheCallerAndNamedInTheReportOnceTheStoreIsBack() throws Exception {
        writer = writer(500);
        sink.down = true;
        CountDownLatch release = blockWriterThread();
        for (int i = 1; i <= 100; i++) {
            writer.enqueue(event(i));
        }
        release.countDown();
        awaitCondition(writer::deliveryFailing);

        for (int i = 101; i <= 303; i++) {
            writer.enqueue(event(i));
        }
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);

        sink.down = false;

        awaitCondition(() -> reports.size() == 1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(103);
        assertThat(writer.lostCount()).isEqualTo(103);
        // ждали все двести: сто в очереди повтора и сто за ними в буфере записи
        assertThat(report.delayedEvents()).isEqualTo(200);
        // «не записано с первого раза» — только батч, которым отказало хранилище; потеря в очереди не пыталась
        assertThat(report.failedBatches()).isEqualTo(1);
        assertThat(writer.failedCount()).isEqualTo(100);
        assertThat(sink.delivered.stream().mapToInt(List::size).sum()).isEqualTo(200);
    }

    @Test
    void retriesDeliverTheFailedBatchExactlyOnce() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(3);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        release.countDown();

        awaitCondition(() -> reports.size() == 1);
        assertThat(sink.attempts.get()).isGreaterThanOrEqualTo(4);
        // отчёт выходит в конце того же захода записи: позже доставка уже не повторится
        assertThat(sink.delivered).hasSize(1);
        assertThat(report(reports).delayedEvents()).isEqualTo(2);
        assertThat(writer.pendingCount()).isZero();
        assertThat(writer.deliveryFailing()).isFalse();
    }

    @Test
    void storeOutageIsVisibleWhileItLasts() throws Exception {
        writer = writer(500);
        sink.down = true;

        writer.enqueue(event(1));
        awaitCondition(writer::deliveryFailing);

        assertThat(writer.deliveryFailing()).isTrue();
        assertThat(writer.pendingCount()).isEqualTo(1);
        assertThat(writer.failedCount()).isEqualTo(1);
    }

    @Test
    void batchIsLimitedToConfiguredSize() throws Exception {
        writer = writer(2);
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        writer.enqueue(event(3));
        writer.enqueue(event(4));
        release.countDown();

        sink.awaitDelivered(2);
        assertThat(sink.delivered).hasSize(2);
        assertThat(sink.delivered.get(0)).hasSize(2);
        assertThat(sink.delivered.get(1)).hasSize(2);
    }

    /**
     * Буфер полон, а нить писателя занята: событие теряется сосчитанным ({@code queue_full}); нить
     * вызова к хранилищу не обращается и возвращается сразу.
     */
    @Test
    void overflowIsDroppedWithoutTouchingTheStoreOnTheCallingThread() throws Exception {
        writer = writer(500);
        CountDownLatch release = blockWriterThread();
        ListAppender<ILoggingEvent> lines = captureLog();

        long started = System.nanoTime();
        for (int i = 1; i <= 101; i++) {
            writer.enqueue(event(i));
        }
        assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(1));

        // хранилище не спрашивали; событие потеряно и названо по типам
        assertThat(sink.attempts.get()).isZero();
        assertThat(writer.lostCount()).isEqualTo(1);
        assertThat(writer.failedCount()).isZero();
        assertThat(writer.pendingCount()).isEqualTo(100);
        detach(lines);
        assertThat(messages(lines, "user_activity_events_lost")).singleElement().asString()
                .isEqualTo("user_activity_events_lost reason=queue_full events=1 by_type={USER_MUTATION=1}");
        release.countDown();
    }

    @Test
    void shutdownWritesWhatTheThreadDidNotReach() throws Exception {
        // сливы не было ни разу: плановик откладывает каждую задачу на час
        writer = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200);
        writer.enqueue(event(1));
        writer.enqueue(event(2));

        writer.shutdown();

        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-1", "user-2");
    }

    @Test
    void storeListenersSeeEveryRejectedWriteAndASingleRecovery() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(2);
        List<RuntimeException> rejections = new CopyOnWriteArrayList<>();
        AtomicInteger recoveries = new AtomicInteger();
        writer.addStoreListener(new UserActivityWriter.StoreListener() {
            @Override
            public void storeFailed(RuntimeException cause) {
                rejections.add(cause);
            }

            @Override
            public void storeRecovered() {
                recoveries.incrementAndGet();
            }
        });
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        release.countDown();

        sink.awaitDelivered(1);
        awaitCondition(() -> recoveries.get() == 1);
        // два отказа записи — два уведомления, возвращение — одно
        assertThat(rejections).hasSize(2);
        assertThat(rejections.get(0)).hasMessage("store down");
        assertThat(recoveries.get()).isEqualTo(1);
    }

    @Test
    void listenerFailureDoesNotStopTheWriteOrTheOtherListeners() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(1);
        AtomicInteger seen = new AtomicInteger();
        writer.addStoreListener(new UserActivityWriter.StoreListener() {
            @Override
            public void storeFailed(RuntimeException cause) {
                throw new IllegalStateException("listener broken");
            }

            @Override
            public void storeRecovered() {
                throw new IllegalStateException("listener broken");
            }
        });
        writer.addStoreListener(new UserActivityWriter.StoreListener() {
            @Override
            public void storeFailed(RuntimeException cause) {
                seen.incrementAndGet();
            }

            @Override
            public void storeRecovered() {
                seen.incrementAndGet();
            }
        });
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        release.countDown();

        sink.awaitDelivered(1);
        // отказ сломанного слушателя не помешал ни записи, ни второму слушателю
        awaitCondition(() -> seen.get() == 2);
    }

    @Test
    void shutdownWithoutRecoveryIsNotARecoveryForStoreListeners() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20);
        List<RuntimeException> rejections = new CopyOnWriteArrayList<>();
        AtomicInteger recoveries = new AtomicInteger();
        losing.addStoreListener(new UserActivityWriter.StoreListener() {
            @Override
            public void storeFailed(RuntimeException cause) {
                rejections.add(cause);
            }

            @Override
            public void storeRecovered() {
                recoveries.incrementAndGet();
            }
        });
        losing.enqueue(event(1));
        awaitCondition(losing::deliveryFailing);

        losing.shutdown();

        // хранилище так и не приняло запись: итог сбоя у слушателей отчёта, а не возвращение
        assertThat(rejections).isNotEmpty();
        assertThat(recoveries.get()).isZero();
    }

    @Test
    void eventsThatWaitedInBufferBehindAFailedBatchCountAsDelayed() throws Exception {
        writer = writer(500);
        sink.failuresRemaining.set(1);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        // нить писателя стоит внутри отказа, пока за не принятым батчем не накопятся новые события
        CountDownLatch refusing = new CountDownLatch(1);
        sink.gate = refusing;

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        writer.enqueue(event(3));
        writer.enqueue(event(4));
        writer.enqueue(event(5));
        refusing.countDown();
        // пока не принятый батч ждёт повтора, новые события копятся у него за спиной
        awaitCondition(writer::deliveryFailing);

        awaitCondition(() -> reports.size() == 1);
        assertThat(sink.delivered.stream().mapToInt(List::size).sum()).isEqualTo(5);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.failedBatches()).isEqualTo(1);
        assertThat(report.delayedEvents()).isEqualTo(5);
        assertThat(report.lostEvents()).isZero();
    }

    /** Ошибка уровня Error в сливе (не RuntimeException) не теряет уже выбранный из буфера батч. */
    @Test
    void batchTakenBeforeAnErrorInTheFlushIsReturnedAndWrittenLater() throws Exception {
        writer = writer(500);
        sink.errorsRemaining.set(1);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        // оба события уходят одним батчем: нить записи занята, пока они не накопятся
        CountDownLatch release = blockWriterThread();
        writer.enqueue(event(1));
        writer.enqueue(event(2));
        release.countDown();

        // после ошибки батч вернулся в очередь повтора и записан с задержкой, а не потерян
        awaitCondition(() -> reports.size() == 1);
        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-1", "user-2");
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.delayedEvents()).isEqualTo(2);
        assertThat(report.lostEvents()).isZero();
        assertThat(writer.lostCount()).isZero();
        assertThat(writer.failedCount()).isEqualTo(2);
        assertThat(writer.pendingCount()).isZero();
    }

    /**
     * Событие, которое хранилище отвергает по содержимому, не встаёт навсегда в голову очереди:
     * батч делится, принятое записывается, отвергнутое уходит в карантин и называется в отчёте.
     */
    @Test
    void poisonEventIsIsolatedAndTheRestOfItsBatchIsWritten() throws Exception {
        writer = writer(500);
        UUID poison = event(4).getId();
        sink.rejected.add(poison);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        AtomicInteger storeFailures = new AtomicInteger();
        writer.addStoreListener(new UserActivityWriter.StoreListener() {
            @Override
            public void storeFailed(RuntimeException cause) {
                storeFailures.incrementAndGet();
            }

            @Override
            public void storeRecovered() {
            }
        });
        // одним батчем: нить записи занята, пока все шесть не накопятся
        CountDownLatch release = blockWriterThread();
        List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            UserActivityEventEntity event = event(i);
            ids.add(event.getId());
            writer.enqueue(event);
        }
        release.countDown();

        awaitCondition(() -> !reports.isEmpty() && writer.pendingCount() == 0);
        assertThat(sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::id))
                .hasSize(5).doesNotContain(poison)
                .containsAll(ids.stream().filter(id -> !id.equals(poison)).toList());
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(1);
        assertThat(report.quarantinedEvents()).containsExactly(poison);
        assertThat(report.delayedEvents()).isEqualTo(5);
        assertThat(report.lastError()).contains("c1_no_mallory");
        assertThat(writer.lostCount()).isEqualTo(1);
        assertThat(writer.failedCount()).isEqualTo(6);
        assertThat(writer.deliveryFailing()).isFalse();
        // отказ по содержимому — не недоступность хранилища: для компонента это не сбой
        assertThat(storeFailures.get()).isZero();
    }

    /** Пока хранилище не принимает ничего, в карантин не уходит ничего: это отказ, а не одно «ядовитое» событие. */
    @Test
    void nothingIsQuarantinedWhileTheStoreRejectsEverything() throws Exception {
        writer = writer(500);
        sink.rejectEverything = true;
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        CountDownLatch release = blockWriterThread();
        for (int i = 1; i <= 4; i++) {
            writer.enqueue(event(i));
        }
        release.countDown();
        // не менее двух заходов повтора: деление успело дойти до одиночных событий
        awaitCondition(() -> sink.attempts.get() >= 4);
        Thread.sleep(300);

        assertThat(reports).isEmpty();
        assertThat(writer.lostCount()).isZero();
        assertThat(writer.pendingCount()).isEqualTo(4);
        assertThat(writer.deliveryFailing()).isTrue();
    }

    @Test
    void lossOnShutdownIsReportedToTheListeners() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        losing.addDeliveryListener(reports::add);
        losing.enqueue(event(1));
        losing.enqueue(event(2));
        awaitCondition(losing::deliveryFailing);

        losing.shutdown();

        assertThat(reports).hasSize(1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(2);
        assertThat(report.delayedEvents()).isZero();
        assertThat(report.failedBatches()).isEqualTo(1);
        assertThat(report.lastError()).isEqualTo("store down");
        // потеря видна и счётчиком страницы, пока отчёт не дошёл до журнала
        assertThat(losing.lostCount()).isEqualTo(2);
    }

    @Test
    void lossReportedOnShutdownDoesNotLoopOnItsOwnRejection() throws Exception {
        // отчёт идёт тем же маршрутом: если хранилище не принимает и его, вторая серия не открывается
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        losing.addDeliveryListener(report -> {
            reports.add(report);
            losing.enqueue(event(99));
        });
        losing.enqueue(event(1));
        awaitCondition(losing::deliveryFailing);

        losing.shutdown();

        assertThat(reports).hasSize(1);
        assertThat(reports.get(0).lostEvents()).isEqualTo(1);
    }

    /** После остановки нить записи не работает: событие пишется в нити вызывающего, а не принятое теряется сосчитанным. */
    @Test
    void eventsArrivingAfterShutdownAreWrittenInTheCallingThreadOrCountedAsLost() throws Exception {
        sink.down = true;
        executor = stalledExecutor();
        UserActivityWriter stopping = new UserActivityWriter(sink, 100, 500, executor, 10, 0);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        stopping.addDeliveryListener(reports::add);
        stopping.shutdown();

        stopping.enqueue(entity(event(1).getId()));
        assertThat(reports).hasSize(1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(1);
        // не доставлено ни одного: потерянное не считается и задержанным
        assertThat(report.delayedEvents()).isZero();
        assertThat(stopping.lostCount()).isEqualTo(1);

        sink.down = false;
        stopping.enqueue(event(2));
        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-2");
        assertThat(reports).hasSize(1);
    }

    /**
     * Плановик остановлен: нить вызова ничего не теряет — не принятый батч и буфер за ним теряет,
     * когда останавливается сам писатель, одним отчётом.
     */
    @Test
    void eventsBufferedBehindAFailedBatchAreCountedAsLostWhenSchedulingStops() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 10, 0);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        writer.enqueue(event(1));
        awaitCondition(writer::deliveryFailing);
        writer.enqueue(event(2));

        executor.shutdown();
        assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();

        // планирование остановлено, но писатель ещё работает: ничего не потеряно и не сообщено
        assertThat(reports).isEmpty();
        assertThat(writer.lostCount()).isZero();
        assertThat(writer.pendingCount()).isEqualTo(2);

        writer.shutdown();

        assertThat(reports).hasSize(1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(2);
        assertThat(report.delayedEvents()).isZero();
        assertThat(report.failedBatches()).isEqualTo(1);
        assertThat(writer.lostCount()).isEqualTo(2);
    }

    // ---------- идентичность потерянных событий и итог серии ----------

    /** Потеря названа счётом и типами; поимённо её называет итог серии — событие журнала. */
    @Test
    void lostEventsAreCountedByTypeInTheLogAndReportedWithTheirIdentity() throws Exception {
        writer = writer(500);
        ListAppender<ILoggingEvent> lines = captureLog();
        try {
            sink.down = true;
            CountDownLatch release = blockWriterThread();
            for (int i = 1; i <= 100; i++) {
                writer.enqueue(event(i));
            }
            release.countDown();
            awaitCondition(writer::deliveryFailing);
            List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
            writer.addDeliveryListener(reports::add);
            for (int i = 101; i <= 203; i++) {
                writer.enqueue(event(i));
            }
            sink.down = false;

            awaitCondition(() -> reports.size() == 1);
            UserActivityWriter.DeliveryReport report = reports.get(0);
            assertThat(report.reason()).isEqualTo("store_recovered");
            assertThat(report.lostEvents()).isEqualTo(3);
            assertThat(report.lostByType()).containsEntry("USER_MUTATION", 3);
            assertThat(report.lost()).extracting(UserActivityWriter.LostEvent::id)
                    .containsExactly(event(201).getId(), event(202).getId(), event(203).getId());
            assertThat(report.lost().get(0).action()).isEqualTo("test.action");
            assertThat(report.lost().get(0).userId()).isEqualTo("user-201");
            assertThat(report.lost().get(0).occurredAt()).isEqualTo(Instant.parse("2026-12-07T10:00:00Z"));
            // пик серии — сто в очереди повтора и сто за ними в буфере записи; ждали с самого первого события
            assertThat(report.bufferSize()).isEqualTo(200);
            assertThat(report.oldestPendingAt()).isEqualTo(Instant.parse("2026-12-07T10:00:00Z"));

            // три потери из нити вызывающего — тремя строками счёта и типов ({@code queue_full}: хранилища
            // нить вызова не касалась), без поимённых строк
            assertThat(messages(lines, "user_activity_events_lost")).hasSize(3).allSatisfy(line -> assertThat(line)
                    .isEqualTo("user_activity_events_lost reason=queue_full events=1 by_type={USER_MUTATION=1}"));
            assertThat(messages(lines, "user_activity_event_enqueued")).isEmpty();
            assertThat(messages(lines, "user_activity_event_lost")).isEmpty();
        } finally {
            detach(lines);
        }
    }

    /** Остановка во время отказа хранилища: потеря сосчитана по типам в журнале приложения и названа поимённо в итоге серии. */
    @Test
    void lossOnShutdownCountsTheLossByTypeAndNamesEveryLostEventInTheReport() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        losing.addDeliveryListener(reports::add);
        ListAppender<ILoggingEvent> lines = captureLog();
        losing.enqueue(event(1));
        losing.enqueue(event(2));
        awaitCondition(losing::deliveryFailing);

        losing.shutdown();
        detach(lines);

        assertThat(reports).hasSize(1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.reason()).isEqualTo("shutdown");
        assertThat(report.lost()).extracting(UserActivityWriter.LostEvent::id)
                .containsExactly(event(1).getId(), event(2).getId());
        assertThat(report.lostByType()).containsEntry("USER_MUTATION", 2);
        assertThat(messages(lines, "user_activity_events_lost")).singleElement().asString()
                .isEqualTo("user_activity_events_lost reason=shutdown events=2 earlier_lost=0 by_type={USER_MUTATION=2}");
    }

    // ---------- журнал приложения без личных данных и содержания событий ----------

    /** В журнале приложения нет ни логина, ни адреса, ни агента, ни сущности, ни подробностей события — и при отбраковке тоже. */
    @Test
    void applicationLogCarriesNeitherLoginsNorAddressesNorEventContent() throws Exception {
        writer = writer(500);
        UUID poison = new UUID(0, 4);
        sink.rejected.add(poison);
        sink.failureText = "store rejected login-canary from 203.0.113.42";
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        ListAppender<ILoggingEvent> lines = captureLog();
        try {
            // одним батчем: нить записи занята, пока все события не накопятся
            CountDownLatch release = blockWriterThread();
            for (int i = 1; i <= 6; i++) {
                writer.enqueue(i == 4 ? richEvent(poison) : event(i));
            }
            release.countDown();

            awaitCondition(() -> !reports.isEmpty() && writer.pendingCount() == 0);
            // событие журнала называет потерю поимённо — это журнал, не журнал приложения
            assertThat(reports.get(0).quarantinedEvents()).containsExactly(poison);
            assertThat(messages(lines, "user_activity_event_quarantined")).singleElement().asString()
                    .isEqualTo("user_activity_event_quarantined id=" + poison + " type=USER_MUTATION action=test.action"
                            + " error=RejectedBatchException");
            for (String line : textOf(lines)) {
                assertThat(line).doesNotContain("login-canary").doesNotContain("203.0.113.42")
                        .doesNotContain("agent-canary").doesNotContain("entity-canary")
                        .doesNotContain("detail-canary").doesNotContain("comment-canary")
                        .doesNotContain("user-").doesNotContain("{\"");
            }
        } finally {
            detach(lines);
        }
    }

    // ---------- метка состояния: итог прошлого запуска ----------

    /** Прошлый запуск не остановился и оставил метку: новый запуск первым своим событием сообщает о потере неизвестного размера. */
    @Test
    void staleMarkerOnStartProducesLossReport() throws Exception {
        Path dir = tempDir.resolve("state");
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter dead = new UserActivityWriter(sink, 100, 500, executor, 10, 200)
                .stateMarker(dir.toString(), "node-a");
        dead.start();
        // процесс «погиб»: остановки не было, метка осталась
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        UserActivityWriter next = new UserActivityWriter(sink, 100, 500, executor, 10, 200)
                .stateMarker(dir.toString(), "node-a");
        next.addDeliveryListener(journaling(next, reports));

        next.start();

        assertThat(reports).hasSize(1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.reason()).isEqualTo("unclean_shutdown");
        assertThat(report.lostEventsUnknown()).isTrue();
        assertThat(report.lostEvents()).isZero();
        assertThat(report.lastKnownPending()).isZero();
        assertThat(report.firstFailureAt()).isNotNull();
        assertThat(report.previousStartedAt()).isNotNull();
        assertThat(report.previousMarkerAt()).isNotNull();
        // корректная остановка нового запуска снимает метку
        next.shutdown();
        try (var files = Files.list(dir)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void cleanStopLeavesNoMarkerAndTheNextStartIsSilent() throws Exception {
        Path dir = tempDir.resolve("state");
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        UserActivityWriter first = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200)
                .stateMarker(dir.toString(), "node-b");
        first.start();
        assertThat(markerFile(dir, "node-b")).exists();

        first.shutdown();

        assertThat(dir).isEmptyDirectory();
        UserActivityWriter second = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200)
                .stateMarker(dir.toString(), "node-b");
        second.addDeliveryListener(reports::add);
        second.start();
        assertThat(reports).isEmpty();
        second.shutdown();
        assertThat(dir).isEmptyDirectory();
    }

    /** Пока хранилище не принимает, метка хранит число ждущих событий: его прошлый запуск и назовёт размером возможной потери. */
    @Test
    void markerKeepsTheNumberOfWaitingEventsDuringAnOutage() throws Exception {
        Path dir = tempDir.resolve("state");
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter failing = new UserActivityWriter(sink, 100, 500, executor, 10, 20)
                .stateMarker(dir.toString(), "node-c");
        failing.start();
        failing.enqueue(event(1));
        failing.enqueue(event(2));
        awaitCondition(failing::deliveryFailing);

        awaitCondition(() -> markerContent(dir, "node-c").contains("pending=2"));
        Properties marker = new Properties();
        try (InputStream input = Files.newInputStream(markerFile(dir, "node-c"))) {
            marker.load(input);
        }
        assertThat(marker.getProperty("node")).isEqualTo("node-c");
        assertThat(marker.getProperty("pid")).isEqualTo(Long.toString(ProcessHandle.current().pid()));
        assertThat(marker.getProperty("first_failure_at")).isEqualTo("2026-12-07T10:00:00Z");
    }

    /**
     * Остановка при неработающем хранилище: итог серии сам не принят хранилищем. Он не теряется молча —
     * сохранён в метке состояния и назван строкой журнала приложения, а следующий запуск дописывает его в журнал.
     */
    @Test
    void undeliveredFinalReportIsWrittenByTheNextStart() throws Exception {
        Path dir = tempDir.resolve("state");
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20)
                .stateMarker(dir.toString(), "node-d");
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        losing.addDeliveryListener(journaling(losing, reports));
        losing.start();
        losing.enqueue(event(1));
        losing.enqueue(event(2));
        awaitCondition(losing::deliveryFailing);
        ListAppender<ILoggingEvent> lines = captureLog();

        losing.shutdown();
        detach(lines);

        // одна серия — один отчёт; событие итога не потеряно, а ждёт в метке
        assertThat(reports).hasSize(1);
        assertThat(reports.get(0).lostEvents()).isEqualTo(2);
        assertThat(losing.lostCount()).isEqualTo(2);
        assertThat(messages(lines, "user_activity_delivery_report_undelivered")).singleElement().asString()
                .contains("reason=shutdown").contains("lost_events=2").contains("lost_by_type={USER_MUTATION=2}")
                // текст ошибки хранилища остаётся в итогах — в журнале и в метке
                .doesNotContain("store down").doesNotContain("last_error");
        Properties kept = new Properties();
        try (InputStream input = Files.newInputStream(markerFile(dir, "node-d"))) {
            kept.load(input);
        }
        assertThat(kept.getProperty("stop")).isEqualTo("report_pending");
        assertThat(kept.getProperty("reports")).contains("\"reason\":\"shutdown\"").contains("\"lostEvents\":2");
        UserActivityWriter.DeliveryReport saved = reports.get(0);

        // следующий запуск: хранилище работает — сохранённый итог дописан в журнал, метка снята
        sink.down = false;
        List<UserActivityWriter.DeliveryReport> reportsOfNext = new CopyOnWriteArrayList<>();
        // плановик прошлого запуска остановлен его же остановкой: новый запуск пишет своей нитью писателя
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter next = new UserActivityWriter(sink, 100, 500, executor, 10, 200)
                .stateMarker(dir.toString(), "node-d");
        next.addDeliveryListener(journaling(next, reportsOfNext));
        next.start();

        assertThat(reportsOfNext).containsExactly(saved);
        // итог уходит той же очередью: его пишет нить писателя, а не нить старта
        awaitCondition(() -> sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::id)
                .anyMatch(saved.eventId()::equals));
        assertThat(sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::id))
                .containsExactly(saved.eventId());
        next.shutdown();
        assertThat(dir).isEmptyDirectory();
    }

    /**
     * Итог покидает метку только записанным в хранилище: пока хранилище не принимает и событие итога,
     * метка хранит итог и после старта, и после следующей корректной остановки — и считает ждущие события.
     */
    @Test
    void carriedReportStaysInTheMarkerUntilTheStoreAcceptsItsEvent() throws Exception {
        Path dir = tempDir.resolve("state");
        UserActivityWriter.DeliveryReport saved = loseEventsAtShutdown(dir, "node-f");
        sink.down = true;
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        UserActivityWriter carrying = new UserActivityWriter(sink, 100, 500, Executors.newSingleThreadScheduledExecutor(), 10, 20)
                .stateMarker(dir.toString(), "node-f");
        carrying.addDeliveryListener(journaling(carrying, reports));

        long started = System.nanoTime();
        carrying.start();

        // раздача итогов при старте не ждёт хранилища
        assertThat(System.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(2));
        assertThat(reports).containsExactly(saved);
        // событие итога ждёт хранилища, но нить писателя может держать его в попытке записи: счётчик ждущих
        // на это время меньше — ждём, а не читаем сразу после старта
        awaitCondition(() -> carrying.pendingCount() == 1);
        assertThat(markerProperty(dir, "node-f", "reports")).contains("\"reason\":\"shutdown\"");
        // отказ принимает нить писателя: она же называет метке число ждущих
        awaitCondition(() -> markerContent(dir, "node-f").contains("pending=1"));
        carrying.enqueue(event(3));
        awaitCondition(() -> markerContent(dir, "node-f").contains("pending=2"));
        carrying.shutdown();

        assertThat(markerContent(dir, "node-f")).contains("stop=report_pending");
        assertThat(markerProperty(dir, "node-f", "reports")).contains("\"reason\":\"shutdown\"");
        assertThat(carrying.lostCount()).isEqualTo(2);

        // хранилище вернулось: третий запуск дописывает итог одного и того же содержания — одним событием
        sink.down = false;
        List<UserActivityWriter.DeliveryReport> reportsOfThird = new CopyOnWriteArrayList<>();
        UserActivityWriter third = new UserActivityWriter(sink, 100, 500, Executors.newSingleThreadScheduledExecutor(), 10, 200)
                .stateMarker(dir.toString(), "node-f");
        third.addDeliveryListener(journaling(third, reportsOfThird));
        third.start();

        // первый итог — потеря первого запуска, второй — потеря самого события перенесённого итога и события 3
        assertThat(reportsOfThird).extracting(UserActivityWriter.DeliveryReport::reason)
                .containsExactly("shutdown", "shutdown");
        assertThat(reportsOfThird.get(0).lost()).extracting(UserActivityWriter.LostEvent::id)
                .containsExactly(event(1).getId(), event(2).getId());
        assertThat(reportsOfThird.get(1).lost()).extracting(UserActivityWriter.LostEvent::id)
                .containsExactly(saved.eventId(), event(3).getId());
        awaitCondition(() -> sink.delivered.stream().flatMap(List::stream).count() == 2);
        assertThat(sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::id))
                .containsExactly(saved.eventId(), reportsOfThird.get(1).eventId());
        third.shutdown();
        assertThat(dir).isEmptyDirectory();
    }

    /**
     * Переносящий итог запуск погиб (остановки не было): следующий запуск сообщает и о некорректной
     * остановке, и о ждавшем итоге, и ждущие события того запуска названы поимённо.
     */
    @Test
    void killedRunCarryingAReportIsReportedTogetherWithTheCarriedOne() throws Exception {
        Path dir = tempDir.resolve("state");
        UserActivityWriter.DeliveryReport saved = loseEventsAtShutdown(dir, "node-g");
        sink.down = true;
        List<UserActivityWriter.DeliveryReport> ignored = new CopyOnWriteArrayList<>();
        ScheduledExecutorService killedExecutor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter killed = new UserActivityWriter(sink, 100, 500, killedExecutor, 10, 20)
                .stateMarker(dir.toString(), "node-g");
        killed.addDeliveryListener(journaling(killed, ignored));
        killed.start();
        killed.enqueue(event(3));
        awaitCondition(() -> markerContent(dir, "node-g").contains("pending=2"));
        // процесс «погиб»: остановки не было
        killedExecutor.shutdownNow();

        sink.down = false;
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        UserActivityWriter next = new UserActivityWriter(sink, 100, 500, Executors.newSingleThreadScheduledExecutor(), 10, 200)
                .stateMarker(dir.toString(), "node-g");
        next.addDeliveryListener(journaling(next, reports));

        next.start();

        assertThat(reports).extracting(UserActivityWriter.DeliveryReport::reason)
                .containsExactly("shutdown", "unclean_shutdown");
        assertThat(reports.get(1).lastKnownPending()).isEqualTo(2);
        assertThat(reports.get(1).previousStartedAt()).isNotNull();
        awaitCondition(() -> sink.delivered.stream().flatMap(List::stream).count() == 2);
        assertThat(sink.delivered.stream().flatMap(List::stream)).extracting(UserActivityEvent::id)
                .contains(saved.eventId(), reports.get(1).eventId());
        next.shutdown();
        assertThat(dir).isEmptyDirectory();
    }

    /**
     * Падение между записью события итога и снятием метки: следующий запуск повторяет итог с тем же
     * идентификатором, и хранилище, не принимающее один идентификатор дважды, оставляет одну строку.
     */
    @Test
    void reportRepeatedAfterACrashBetweenStoreCommitAndMarkerRewriteIsWrittenOnce() throws Exception {
        Path dir = tempDir.resolve("state");
        UserActivityWriter.DeliveryReport saved = loseEventsAtShutdown(dir, "node-h");
        String markerBeforeDelivery = Files.readString(markerFile(dir, "node-h"));
        sink.down = false;
        sink.dedupe = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter delivering = new UserActivityWriter(sink, 100, 500, executor, 10, 200)
                .stateMarker(dir.toString(), "node-h");
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        delivering.addDeliveryListener(journaling(delivering, reports));
        delivering.start();
        delivering.shutdown();
        assertThat(reports).containsExactly(saved);

        // хранилище приняло событие, процесс погиб до перезаписи метки: метка всё ещё хранит итог
        Files.writeString(markerFile(dir, "node-h"), markerBeforeDelivery);
        UserActivityWriter afterCrash = new UserActivityWriter(sink, 100, 500, Executors.newSingleThreadScheduledExecutor(), 10, 200)
                .stateMarker(dir.toString(), "node-h");
        List<UserActivityWriter.DeliveryReport> repeated = new CopyOnWriteArrayList<>();
        afterCrash.addDeliveryListener(journaling(afterCrash, repeated));

        afterCrash.start();

        assertThat(repeated).containsExactly(saved);
        assertThat(sink.delivered.stream().flatMap(List::stream).filter(event -> saved.eventId().equals(event.id()))).hasSize(1);
        afterCrash.shutdown();
        assertThat(dir).isEmptyDirectory();
    }

    /** Остановка при неработающем хранилище: потеряны два события, их итог сохранён в метке. */
    private UserActivityWriter.DeliveryReport loseEventsAtShutdown(Path dir, String node) throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20).stateMarker(dir.toString(), node);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        losing.addDeliveryListener(journaling(losing, reports));
        losing.start();
        losing.enqueue(event(1));
        losing.enqueue(event(2));
        awaitCondition(losing::deliveryFailing);
        losing.shutdown();
        assertThat(reports).hasSize(1);
        return reports.get(0);
    }

    /** Слушатель, как рекордер журнала: пишет итог событием через тот же писатель — с идентификатором из содержания итога. */
    private static Consumer<UserActivityWriter.DeliveryReport> journaling(UserActivityWriter writer,
                                                                          List<UserActivityWriter.DeliveryReport> seen) {
        return report -> {
            seen.add(report);
            writer.enqueue(entity(report.eventId()));
        };
    }

    /** Метка чужого работающего процесса (одно имя узла у двух экземпляров) не читается, не перезаписывается и не снимается. */
    @Test
    void markerHeldByAnotherRunningProcessIsNotTouched() throws Exception {
        Path dir = tempDir.resolve("state");
        Files.createDirectories(dir);
        Process neighbour = new ProcessBuilder("sleep", "30").start();
        try {
            Path file = dir.resolve(DeliveryStateMarker.fileName("node-e"));
            String foreign = "node=node-e\npid=" + neighbour.pid() + "\nstarted_at=2026-12-09T00:00:00Z\n"
                    + "updated_at=2026-12-09T01:00:00Z\npending=4\n";
            Files.writeString(file, foreign);
            List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
            UserActivityWriter sharing = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200)
                    .stateMarker(dir.toString(), "node-e");
            sharing.addDeliveryListener(reports::add);

            sharing.start();
            sharing.shutdown();

            // чужая метка не выдана за падение этого узла и осталась хозяину
            assertThat(reports).isEmpty();
            assertThat(Files.readString(file)).isEqualTo(foreign);
        } finally {
            neighbour.destroyForcibly();
        }
    }

    /** Обычное событие остаётся асинхронным: цена вызова не изменилась, пишет его нить писателя. */
    @Test
    void ordinaryEventKeepsWaitingForTheWriterThread() throws Exception {
        writer = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200);

        writer.enqueue(event(1));

        assertThat(sink.delivered).isEmpty();
        assertThat(writer.pendingCount()).isEqualTo(1);
    }

    /** Запись журнала о самом себе идёт той же очередью: нить вызова к хранилищу не обращается. */
    @Test
    void journalSelfEventIsEnqueuedNotWrittenByTheCallingThread() throws Exception {
        writer = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200);
        UserActivityEventEntity self = entity(new UUID(0, 7));

        writer.enqueue(self);

        assertThat(sink.attempts.get()).isZero();
        assertThat(writer.pendingCount()).isEqualTo(1);
    }

    // ---------- один владелец очереди до конца остановки ----------

    /**
     * Приёмник держит нить писателя в записи дольше, чем остановка готова ждать, и не реагирует на прерывание:
     * остановка не забирает очередь и не пишет рядом — одновременно выполняется одна запись. Такая остановка
     * некорректна: ничего не объявлено потерянным, метка остаётся, а нить писателя заканчивает запись сама.
     */
    @Test
    void stuckSinkKeepsTheQueueWithTheWriterThreadAndNeverWritesInParallel() throws Exception {
        BlockingSink slow = new BlockingSink();
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(slow, 100, 500, executor, 10, 200).stateMarker(tempDir.toString(), "node-1")
                .shutdownThreadWaitMillis(100);
        writer.start();
        writer.enqueue(event(1));
        slow.awaitEntered();
        writer.enqueue(event(2));

        writer.shutdown();

        assertThat(slow.maxInFlight).hasValue(1);
        assertThat(slow.delivered).isEmpty();
        assertThat(writer.lostCount()).isZero();
        // остановка некорректна: метка осталась на диске — следующий запуск сообщит, что потери неизвестны
        assertThat(markerFile(tempDir, "node-1")).exists();
        // первое событие — в записи нити писателя, второе ждёт её в буфере
        assertThat(writer.pendingCount()).isEqualTo(1);

        // нить писателя заканчивает запись сама, по одному вызову за раз: доставлено всё, ничего не потеряно
        slow.release();
        awaitCondition(() -> writer.pendingCount() == 0);
        assertThat(slow.maxInFlight).hasValue(1);
        assertThat(deliveredIds(slow.delivered)).containsExactly(event(1).getId(), event(2).getId());
        assertThat(writer.lostCount()).isZero();
    }

    /** Остановка пишет накопленное порциями не больше batch-max-size, как штатная запись: 1200 событий уходят тремя. */
    @Test
    void shutdownWritesTheBacklogInPortionsOfTheBatchMaximum() throws Exception {
        writer = new UserActivityWriter(sink, 2000, 500, stalledExecutor(), 10, 200);
        List<UUID> ids = new ArrayList<>();
        for (int number = 1; number <= 1200; number++) {
            writer.enqueue(event(number));
            ids.add(event(number).getId());
        }

        writer.shutdown();

        assertThat(sink.delivered).extracting(List::size).containsExactly(500, 500, 200);
        assertThat(deliveredIds(sink.delivered)).containsExactlyElementsOf(ids);
        assertThat(writer.lostCount()).isZero();
    }

    /**
     * Пришедшие после остановки события ждут нить, владеющую очередью, но их очередь не безгранична:
     * вместимость — как у основного буфера, сверх неё событие теряется сосчитанным с причиной shutdown.
     */
    @Test
    void lateEventsAreBoundedByTheBufferCapacity() throws Exception {
        BlockingSink slow = new BlockingSink();
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(slow, 100, 500, executor, 10, 200).shutdownThreadWaitMillis(100);
        writer.enqueue(event(1));
        slow.awaitEntered();
        // остановка не дождалась нити писателя: очередь остаётся у неё
        writer.shutdown();
        ListAppender<ILoggingEvent> log = captureLog();
        try {
            // буфер вмещает 100 событий: сто первое уже не ждёт
            for (int number = 2; number <= 102; number++) {
                writer.enqueue(event(number));
            }

            assertThat(writer.pendingCount()).isEqualTo(100);
            assertThat(writer.lostCount()).isEqualTo(1);
            assertThat(messages(log, "user_activity_events_lost")).anySatisfy(line -> assertThat(line).contains("reason=shutdown"));
        } finally {
            detach(log);
            slow.release();
        }
    }

    // ---------- прочие потери ----------

    /** Строка, из которой не собрать событие контракта, не запишется никогда: теряется сосчитанной и названной по типам. */
    @Test
    void eventWithoutAContractIsLostCountedAndNamedByType() throws Exception {
        writer = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        ListAppender<ILoggingEvent> lines = captureLog();
        UserActivityEventEntity broken = UserActivityEventEntity.builder().id(new UUID(0, 11))
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z")).userId("user-11")
                .action("test.action").result(ActivityResult.SUCCESS).build();
        writer.enqueue(broken);
        writer.enqueue(event(12));

        writer.shutdown();
        detach(lines);

        // событие без типа потеряно и сосчитано по типам; сосед записан
        assertThat(writer.lostCount()).isEqualTo(1);
        assertThat(writer.failedCount()).isEqualTo(1);
        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::id).containsExactly(event(12).getId());
        assertThat(messages(lines, "user_activity_events_lost")).singleElement().asString()
                .isEqualTo("user_activity_events_lost reason=no_contract events=1 by_type={unknown=1}");
        assertThat(textOf(lines)).allSatisfy(line -> assertThat(line).doesNotContain("user-11"));
        assertThat(reports).hasSize(1);
        assertThat(reports.get(0).lostByType()).containsEntry("unknown", 1);
        assertThat(reports.get(0).lost()).extracting(UserActivityWriter.LostEvent::id).containsExactly(broken.getId());
    }

    @Test
    void eventsDroppedBeforeTheQueueAreCountedApartFromLostAndFailedOnes() throws Exception {
        writer = writer(500);
        writer.countDropped();
        writer.countDropped();

        assertThat(writer.droppedCount()).isEqualTo(2);
        assertThat(writer.lostCount()).isZero();
        assertThat(writer.failedCount()).isZero();
    }

    private UserActivityWriter writer(int batchSize) {
        executor = Executors.newSingleThreadScheduledExecutor();
        return new UserActivityWriter(sink, 100, batchSize, executor, 10, 200);
    }

    /** Плановик, который откладывает любую задачу на час и после shutdown её не выполняет. */
    private ScheduledThreadPoolExecutor stalledExecutor() {
        ScheduledThreadPoolExecutor stalled = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                return super.schedule(command, 1, TimeUnit.HOURS);
            }
        };
        stalled.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return stalled;
    }

    private static Path markerFile(Path dir, String node) {
        return dir.resolve(DeliveryStateMarker.fileName(node));
    }

    /** Значение свойства метки: в файле двоеточия экранированы, сравнивать надо прочитанное. */
    private static String markerProperty(Path dir, String node, String key) {
        Properties marker = new Properties();
        try (InputStream input = Files.newInputStream(markerFile(dir, node))) {
            marker.load(input);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        return marker.getProperty(key);
    }

    private static String markerContent(Path dir, String node) {
        try {
            return Files.readString(markerFile(dir, node));
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    /** Строки журнала приложения от писателя: по ним потеря и итог серии должны быть узнаваемы. */
    private static ListAppender<ILoggingEvent> captureLog() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        writerLogger().addAppender(appender);
        return appender;
    }

    private static void detach(ListAppender<ILoggingEvent> appender) {
        writerLogger().detachAppender(appender);
        appender.stop();
    }

    private static Logger writerLogger() {
        return (Logger) LoggerFactory.getLogger(UserActivityWriter.class);
    }

    private static List<String> messages(ListAppender<ILoggingEvent> appender, String event) {
        return appender.list.stream().filter(line -> line.getLevel() == Level.ERROR || line.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage).filter(message -> message.startsWith(event + " ")).toList();
    }

    /** Всё, что писатель записал в журнал приложения: строки вместе с текстами исключений. */
    private static List<String> textOf(ListAppender<ILoggingEvent> appender) {
        List<String> text = new java.util.ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            text.add(event.getFormattedMessage());
            for (IThrowableProxy cause = event.getThrowableProxy(); cause != null; cause = cause.getCause()) {
                text.add(cause.getClassName() + ": " + cause.getMessage());
            }
        }
        return text;
    }

    private static UserActivityWriter.DeliveryReport report(List<UserActivityWriter.DeliveryReport> reports) {
        return reports.get(0);
    }

    /** Идентификаторы событий в том порядке, в каком они доставлены. */
    private static List<UUID> deliveredIds(List<List<UserActivityEvent>> delivered) {
        return delivered.stream().flatMap(List::stream).map(UserActivityEvent::id).toList();
    }

    /** Занимает единственную нить писателя до отпирания защёлки (или до interrupt). */
    private CountDownLatch blockWriterThread() {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        executor.execute(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        return release;
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && !condition.getAsBoolean()) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).as("condition within 5 seconds").isTrue();
    }

    private static UserActivityEventEntity event(int number) {
        return entity(new UUID(0, number));
    }

    private static UserActivityEventEntity entity(UUID id) {
        return UserActivityEventEntity.builder()
                .id(id)
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("user-" + id.getLeastSignificantBits())
                .eventType(UserActivityType.USER_MUTATION)
                .action("test.action")
                .result(ActivityResult.SUCCESS)
                .build();
    }

    /** Событие со всем, чего в журнале приложения быть не должно: логин, адрес, агент, сущность, подробности, текст. */
    private static UserActivityEventEntity richEvent(UUID id) {
        return UserActivityEventEntity.builder()
                .id(id)
                .occurredAt(Instant.parse("2026-12-07T10:00:00Z"))
                .userId("login-canary")
                .eventType(UserActivityType.USER_MUTATION)
                .action("test.action")
                .entityType("run")
                .entityId("entity-canary")
                .ip("203.0.113.42")
                .userAgent("agent-canary")
                .errorMessage("comment-canary")
                .detailsJson("{\"comment\":\"comment-canary\",\"note\":\"detail-canary\"}")
                .result(ActivityResult.SUCCESS)
                .build();
    }

    /**
     * Приёмник, который не реагирует на прерывание: первую запись держит, пока её не отпустят, и считает,
     * сколько записей выполняется одновременно.
     */
    private static final class BlockingSink implements UserActivityEventSink {

        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger maxInFlight = new AtomicInteger();
        private final List<List<UserActivityEvent>> delivered = new CopyOnWriteArrayList<>();

        @Override
        public void append(List<UserActivityEvent> events) {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                if (first.compareAndSet(true, false)) {
                    entered.countDown();
                    boolean interrupted = false;
                    while (true) {
                        try {
                            release.await();
                            break;
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                delivered.add(events);
            } finally {
                inFlight.decrementAndGet();
            }
        }

        void awaitEntered() throws InterruptedException {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        }

        void release() {
            release.countDown();
        }
    }

    /** Адаптер, который помнит доставленные батчи и отказывает заданное число раз или пока «лежит». */
    private static final class RecordingSink implements UserActivityEventSink {

        private final List<List<UserActivityEvent>> delivered = new CopyOnWriteArrayList<>();
        private final AtomicInteger failuresRemaining = new AtomicInteger();
        private final AtomicInteger errorsRemaining = new AtomicInteger();
        private final AtomicInteger attempts = new AtomicInteger();
        /** События, которые база отвергает по содержимому (ограничение таблицы), — с любым батчем. */
        private final java.util.Set<UUID> rejected = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** Как хранилище с ограничением по идентификатору: событие с тем же идентификатором не принимается дважды. */
        private final java.util.Set<UUID> stored = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private volatile boolean rejectEverything;
        private volatile boolean down;
        /** Нить писателя ждёт эту защёлку внутри первой попытки записи. */
        private volatile CountDownLatch gate;
        private volatile boolean dedupe;
        /** Текст отказа хранилища: уходит в итог серии, но не в журнал приложения. */
        private volatile String failureText = "store down";

        @Override
        public void append(List<UserActivityEvent> events) {
            attempts.incrementAndGet();
            CountDownLatch waiting = gate;
            if (waiting != null) {
                gate = null;
                try {
                    waiting.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            if (dedupe) {
                events = events.stream().filter(event -> stored.add(event.id())).toList();
                if (events.isEmpty()) {
                    return;
                }
            }
            if (errorsRemaining.getAndDecrement() > 0) {
                throw new AssertionError("error in the flush, not a runtime exception");
            }
            if (rejectEverything || events.stream().anyMatch(event -> rejected.contains(event.id()))) {
                throw new UserActivityEventSink.RejectedBatchException(
                        "User activity store rejected the batch: constraint c1_no_mallory", null);
            }
            if (down || failuresRemaining.get() > 0 && failuresRemaining.decrementAndGet() >= 0) {
                throw new IllegalStateException(failureText);
            }
            delivered.add(events);
        }

        void awaitDelivered(int expected) throws InterruptedException {
            awaitCondition(() -> delivered.size() == expected);
        }
    }
}

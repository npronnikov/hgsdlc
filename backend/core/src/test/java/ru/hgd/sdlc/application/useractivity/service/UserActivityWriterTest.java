package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class UserActivityWriterTest {

    private final RecordingSink sink = new RecordingSink();
    private ScheduledExecutorService executor;
    private UserActivityWriter writer;

    @TempDir
    Path spoolDirectory;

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

    @Test
    void eventsBeyondTheRetryBufferAreReportedAsLostOnceTheStoreIsBack() throws Exception {
        writer = writer(500);
        sink.down = true;
        CountDownLatch release = blockWriterThread();
        // первый батч в 100 событий не принят и целиком занимает буфер повтора
        for (int i = 1; i <= 100; i++) {
            writer.enqueue(event(i));
        }
        release.countDown();
        awaitCondition(writer::deliveryFailing);

        // буфер повтора занят первыми ста событиями: сто следующих ждут в буфере записи,
        // а три последних уходят в нить вызывающего — и теряются, потому что повторить их некуда
        for (int i = 101; i <= 203; i++) {
            writer.enqueue(event(i));
        }
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);

        sink.down = false;

        awaitCondition(() -> reports.size() == 1);
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(3);
        assertThat(writer.lostCount()).isEqualTo(3);
        // ждали все двести: сто в очереди повтора и сто за ними в буфере записи
        assertThat(report.delayedEvents()).isEqualTo(200);
        assertThat(report.failedBatches()).isEqualTo(4);
        // «не записано с первого раза» — первый батч и три события из нити вызывающего
        assertThat(writer.failedCount()).isEqualTo(103);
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
    void undeliveredEventsAreSpooledOnShutdownAndReplayedOnTheNextStart() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter failing = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        UUID first = event(1).getId();
        UUID second = event(2).getId();
        failing.enqueue(entity(first));
        failing.enqueue(entity(second));
        awaitCondition(() -> sink.attempts.get() >= 1);

        failing.shutdown();

        List<Path> spoolFiles;
        try (Stream<Path> files = Files.list(spoolDirectory)) {
            spoolFiles = files.toList();
        }
        assertThat(spoolFiles).hasSize(1);
        List<String> lines = Files.readAllLines(spoolFiles.get(0));
        assertThat(lines).hasSize(2);
        assertThat(ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson.read(lines.get(0)).id()).isEqualTo(first);
        assertThat(ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson.read(lines.get(1)).id()).isEqualTo(second);

        Instant spilledAt = Files.getLastModifiedTime(spoolFiles.get(0)).toInstant();

        // следующий старт: хранилище работает — выгруженное записывается тем же контрактом
        // раньше новых событий, а сбой прошлой серии закрывается отчётом
        sink.down = false;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter restarted = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        restarted.addDeliveryListener(reports::add);
        // нить записи занята, пока не накопится всё ждущее: выгруженное и новое событие
        CountDownLatch release = blockWriterThread();
        restarted.replaySpool();
        restarted.enqueue(event(3));
        release.countDown();

        sink.awaitDelivered(2);
        awaitCondition(() -> reports.size() == 1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-1", "user-2");
        assertThat(sink.delivered.get(1)).extracting(UserActivityEvent::userId).containsExactly("user-3");
        UserActivityWriter.DeliveryReport report = report(reports);
        assertThat(report.firstFailureAt()).isEqualTo(spilledAt);
        // с задержкой записаны оба события пакета и то, что ждало за ним
        assertThat(report.delayedEvents()).isEqualTo(3);
        assertThat(report.lostEvents()).isZero();
        assertThat(report.lastError()).isEqualTo("undelivered before restart");
        try (Stream<Path> files = Files.list(spoolDirectory)) {
            assertThat(files).isEmpty();
        }
    }

    /**
     * Файл выгрузки живёт, пока хранилище не примет прочитанные из него события: останов до того
     * оставляет их на диске, а не только в памяти.
     */
    @Test
    void spooledFileStaysUntilTheStoreAcceptsIt() throws Exception {
        sink.down = true;
        Path file = spoolDirectory.resolve("user-activity-spool-1-undelivered.ndjson");
        Files.writeString(file, UserActivityEventJson.write(UserActivityEventMapper.toContract(event(1))) + "\n"
                + UserActivityEventJson.write(UserActivityEventMapper.toContract(event(2))) + "\n");
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter failing = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        failing.replaySpool();
        awaitCondition(() -> sink.attempts.get() >= 1);

        // хранилище отвергло батч: события не приняты, значит файл не удалён
        assertThat(Files.exists(file)).as("the spool file outlives a rejected replay").isTrue();

        failing.shutdown();

        // корректный останов без восстановления не выгружает то, что уже лежит в файле: он один
        try (Stream<Path> files = Files.list(spoolDirectory)) {
            assertThat(files.toList()).containsExactly(file);
        }

        // следующий старт: хранилище работает — файл удалён только после того, как принял события
        sink.down = false;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter restarted = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        restarted.replaySpool();

        sink.awaitDelivered(1);
        awaitCondition(() -> !Files.exists(file));
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-1", "user-2");
    }

    @Test
    void eventsBufferedBehindAFailedBatchAreNotForgottenWhenSchedulingStops() throws Exception {
        // не принятый батч ждёт повтора, за ним в буфере — ещё событие; повтор приходит уже после
        // остановки плановика: остаток буфера обязан уйти в тот же пакет на диске
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 10, 0, spoolDirectory);
        writer.enqueue(event(1));
        awaitCondition(writer::deliveryFailing);
        writer.enqueue(event(2));

        executor.shutdown();
        assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();

        try (Stream<Path> files = Files.list(spoolDirectory)) {
            Path file = files.toList().get(0);
            assertThat(Files.readAllLines(file)).hasSize(2);
        }
    }

    @Test
    void eventsArrivingAfterShutdownAreWrittenInTheCallingThreadOrSpooled() throws Exception {
        sink.down = true;
        executor = stalledExecutor();
        UserActivityWriter stopping = new UserActivityWriter(sink, 100, 500, executor, 10, 0, spoolDirectory);
        stopping.shutdown();

        stopping.enqueue(entity(event(1).getId()));
        try (Stream<Path> files = Files.list(spoolDirectory)) {
            assertThat(files.map(file -> file.getFileName().toString()).toList()).singleElement()
                    .satisfies(name -> assertThat(name).startsWith("user-activity-spool-").endsWith(".ndjson"));
        }

        sink.down = false;
        stopping.enqueue(event(2));
        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-2");
    }

    @Test
    void damagedSpoolFileIsPutAsideAndTheRestIsReplayed() throws Exception {
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        Files.writeString(spoolDirectory.resolve("user-activity-spool-1-broken.ndjson"), "{not json\n");
        Files.writeString(spoolDirectory.resolve("user-activity-spool-2-intact.ndjson"),
                ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson.write(
                        UserActivityEventMapper.toContract(event(1))) + "\n");
        // недописанный временный файл повтор не читает
        Files.writeString(spoolDirectory.resolve("user-activity-spool-0-partial.ndjson.tmp"), "{");

        writer.replaySpool();

        sink.awaitDelivered(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-1");
        try (Stream<Path> files = Files.list(spoolDirectory)) {
            assertThat(files.map(file -> file.getFileName().toString()).sorted().toList()).containsExactly(
                    "user-activity-spool-0-partial.ndjson.tmp", "user-activity-spool-1-broken.ndjson.corrupt");
        }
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

    @Test
    void overflowIsWrittenInTheCallingThreadInsteadOfBeingDropped() throws Exception {
        writer = writer(500);
        CountDownLatch release = blockWriterThread();

        for (int i = 1; i <= 101; i++) {
            writer.enqueue(event(i));
        }

        assertThat(sink.delivered).hasSize(1);
        assertThat(sink.delivered.get(0)).extracting(UserActivityEvent::userId).containsExactly("user-101");
        assertThat(writer.failedCount()).isZero();
        release.countDown();
    }

    @Test
    void shutdownWritesWhatTheThreadDidNotReach() throws Exception {
        // сливы не было ни разу: плановик откладывает каждую задачу на час
        writer = new UserActivityWriter(sink, 100, 500, stalledExecutor(), 10, 200, null);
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
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20, null);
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
        CountDownLatch release = blockWriterThread();

        writer.enqueue(event(1));
        writer.enqueue(event(2));
        release.countDown();
        // пока не принятый батч ждёт повтора, новые события копятся у него за спиной
        awaitCondition(writer::deliveryFailing);
        writer.enqueue(event(3));
        writer.enqueue(event(4));
        writer.enqueue(event(5));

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

    /** С каталогом выгрузки отбракованное событие лежит в файле карантина; повтор выгрузки его не читает. */
    @Test
    void quarantinedEventIsKeptInAFileUnderTheSpoolDirectory() throws Exception {
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        UUID poison = event(2).getId();
        sink.rejected.add(poison);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        CountDownLatch release = blockWriterThread();
        writer.enqueue(event(1));
        writer.enqueue(event(2));
        writer.enqueue(event(3));
        release.countDown();

        awaitCondition(() -> !reports.isEmpty() && writer.pendingCount() == 0);
        Path file = spoolDirectory.resolve("quarantine/user-activity-quarantine-" + poison + ".ndjson");
        assertThat(Files.exists(file)).isTrue();
        assertThat(UserActivityEventJson.read(Files.readString(file).trim()).id()).isEqualTo(poison);

        writer.replaySpool();

        assertThat(writer.pendingCount()).isZero();
        assertThat(sink.delivered.stream().flatMap(List::stream)).hasSize(2);
    }

    /**
     * Событие, прочитанное из файла выгрузки и отвергнутое хранилищем, ждёт свидетеля — любого
     * другого принятого события; получив его, уходит в карантин и освобождает файл выгрузки.
     */
    @Test
    void poisonEventReadFromASpoolFileIsQuarantinedAndTheFileReleased() throws Exception {
        UUID poison = event(2).getId();
        sink.rejected.add(poison);
        Path file = spoolDirectory.resolve("user-activity-spool-1-undelivered.ndjson");
        Files.writeString(file, UserActivityEventJson.write(UserActivityEventMapper.toContract(event(1))) + "\n"
                + UserActivityEventJson.write(UserActivityEventMapper.toContract(event(2))) + "\n");
        executor = Executors.newSingleThreadScheduledExecutor();
        writer = new UserActivityWriter(sink, 100, 500, executor, 10, 50, spoolDirectory);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);

        writer.replaySpool();
        // одно отвергнутое событие в очереди: без свидетеля оно остаётся — вдруг хранилище просто недоступно
        awaitCondition(() -> writer.pendingCount() == 1);
        Thread.sleep(1_500);
        assertThat(reports).isEmpty();
        assertThat(writer.lostCount()).isZero();
        assertThat(Files.exists(file)).as("the spool file is kept while its event is still pending").isTrue();

        // пришло новое событие: хранилище его принимает — значит, отвергнутое и есть «яд»
        writer.enqueue(event(3));

        awaitCondition(() -> !reports.isEmpty() && writer.pendingCount() == 0);
        assertThat(Files.exists(file)).isFalse();
        assertThat(Files.exists(spoolDirectory.resolve("quarantine/user-activity-quarantine-" + poison + ".ndjson")))
                .isTrue();
        UserActivityWriter.DeliveryReport report = reports.get(0);
        assertThat(report.lostEvents()).isEqualTo(1);
        assertThat(report.quarantinedEvents()).containsExactly(poison);
        assertThat(report.delayedEvents()).isEqualTo(1);
        assertThat(sink.delivered.stream().flatMap(List::stream).map(UserActivityEvent::userId))
                .containsExactly("user-1", "user-3");
    }

    @Test
    void lossOnShutdownWithoutASpoolDirectoryIsReportedToTheListeners() throws Exception {
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20, null);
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

    /** Каталог выгрузки задан, но запись в него не удалась: потеря закрывает серию сбоя, как и без каталога. */
    @Test
    void failedSpoolWriteIsReportedToTheListenersAsALoss() throws Exception {
        sink.down = true;
        // на месте каталога выгрузки — обычный файл: создать каталог не получится
        Path notADirectory = Files.writeString(spoolDirectory.resolve("spool"), "not a directory");
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20, notADirectory);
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
        assertThat(report.lastError()).isEqualTo("store down");
        assertThat(losing.lostCount()).isEqualTo(2);
    }

    @Test
    void lossReportedOnShutdownDoesNotLoopOnItsOwnRejection() throws Exception {
        // отчёт идёт тем же маршрутом: если хранилище не принимает и его, вторая серия не открывается
        sink.down = true;
        executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter losing = new UserActivityWriter(sink, 100, 500, executor, 10, 20, null);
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

    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    static class MissingSpoolDirectoryTest {

        private final RecordingSink sink = new RecordingSink();
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();

        @AfterEach
        void tearDown() {
            executor.shutdownNow();
        }

        @Test
        void configuredSpoolDirectoryThatDoesNotExistYetIsNotAFailure(
                @TempDir Path parent, org.springframework.boot.test.system.CapturedOutput output) {
            UserActivityWriter writer = new UserActivityWriter(sink, 100, 500, executor, 10, 50, parent.resolve("spool"));

            writer.replaySpool();

            assertThat(output).doesNotContain("user_activity_spool_replay_failed");
            assertThat(writer.pendingCount()).isZero();
        }
    }

    private UserActivityWriter writer(int batchSize) {
        executor = Executors.newSingleThreadScheduledExecutor();
        return new UserActivityWriter(sink, 100, batchSize, executor, 10, 200, null);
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

    private static UserActivityWriter.DeliveryReport report(List<UserActivityWriter.DeliveryReport> reports) {
        return reports.get(0);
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

    /** Адаптер, который помнит доставленные батчи и отказывает заданное число раз или пока «лежит». */
    private static final class RecordingSink implements UserActivityEventSink {

        private final List<List<UserActivityEvent>> delivered = new CopyOnWriteArrayList<>();
        private final AtomicInteger failuresRemaining = new AtomicInteger();
        private final AtomicInteger errorsRemaining = new AtomicInteger();
        private final AtomicInteger attempts = new AtomicInteger();
        /** События, которые база отвергает по содержимому (ограничение таблицы), — с любым батчем. */
        private final java.util.Set<UUID> rejected = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private volatile boolean rejectEverything;
        private volatile boolean down;

        @Override
        public boolean joinsTransaction() {
            return true;
        }

        @Override
        public void append(List<UserActivityEvent> events) {
            attempts.incrementAndGet();
            if (errorsRemaining.getAndDecrement() > 0) {
                throw new AssertionError("error in the flush, not a runtime exception");
            }
            if (rejectEverything || events.stream().anyMatch(event -> rejected.contains(event.id()))) {
                throw new UserActivityEventSink.RejectedBatchException(
                        "User activity store rejected the batch: constraint c1_no_mallory", null);
            }
            if (down || failuresRemaining.get() > 0 && failuresRemaining.decrementAndGet() >= 0) {
                throw new IllegalStateException("store down");
            }
            delivered.add(events);
        }

        void awaitDelivered(int expected) throws InterruptedException {
            awaitCondition(() -> delivered.size() == expected);
        }
    }
}

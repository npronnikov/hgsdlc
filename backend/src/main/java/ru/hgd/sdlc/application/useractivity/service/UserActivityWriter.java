package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Асинхронная запись событий после коммита: одна выделенная нить, ограниченный буфер и адаптер
 * хранилища за портом {@link UserActivityEventSink}. Пока нить занята, события копятся и уходят
 * одним батчем: под нагрузкой одна транзакция (или один набор сообщений) на батч, а не на событие.
 * <p>
 * Отказ хранилища не теряет событие сразу: батч остаётся в очереди повтора и повторяется с
 * растущей паузой, пока хранилище не примет его; итоги сбоя сообщает слушателям
 * ({@link DeliveryReport}). При переполнении буфера событие пишется в вызывающей нити ценой
 * задержки ответа. При остановке очередь сливается синхронно; что не успело — выгружается
 * в локальный буфер на диске (если он задан) и записывается при следующем старте.
 * <p>
 * Повтор выгруженного идёт при старте, когда все бины уже созданы: иначе отчёт о повторе
 * уходит раньше, чем на него подпишется {@link AuditDeliveryReporter}.
 */
@Component
public class UserActivityWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(UserActivityWriter.class);
    private static final long MIN_BACKOFF_MILLIS = 1_000;
    private static final long MAX_BACKOFF_MILLIS = 60_000;
    private static final long SHUTDOWN_THREAD_WAIT_MILLIS = 5_000;
    private static final long SHUTDOWN_FLUSH_MILLIS = 10_000;
    private static final long SHUTDOWN_RETRY_PAUSE_MILLIS = 500;
    private static final String SPOOL_PREFIX = "user-activity-spool-";
    private static final String SPOOL_SUFFIX = ".ndjson";
    private static final String SPOOL_TEMP_SUFFIX = ".tmp";
    private static final String SPOOL_CORRUPT_SUFFIX = ".corrupt";
    private static final String SPOOLED_BEFORE_RESTART = "undelivered before restart";

    private final UserActivityEventSink sink;
    private final BlockingQueue<UserActivityEventEntity> buffer;
    private final ScheduledExecutorService executor;
    private final int batchSize;
    private final int capacity;
    private final long minBackoffMillis;
    private final long shutdownFlushMillis;
    private final Path spoolDirectory;
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong lostCount = new AtomicLong();

    /** Батчи, которые хранилище не приняло, — в порядке поступления. */
    private final ConcurrentLinkedDeque<List<UserActivityEvent>> retry = new ConcurrentLinkedDeque<>();
    private final List<Consumer<DeliveryReport>> deliveryListeners = new CopyOnWriteArrayList<>();
    private volatile long backoffMillis;
    /** Текущий сбой доставки; null — хранилище принимает события. */
    private volatile FailureEpisode episode;
    private volatile boolean stopped;
    private volatile boolean running;
    /** Идёт выгрузка на диск: отчёт о закрытой серии не должен открыть новую серию теми же событиями. */
    private boolean closing;

    @Autowired
    public UserActivityWriter(UserActivityEventSink sink, AuditUserActivityProperties properties) {
        this(sink, properties.getQueueCapacity(), properties.getBatchMaxSize(), Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "user-activity-writer");
            thread.setDaemon(true);
            return thread;
        }), MIN_BACKOFF_MILLIS, SHUTDOWN_FLUSH_MILLIS, spoolDirectory(properties.getSpoolDir()));
    }

    UserActivityWriter(UserActivityEventSink sink, int queueCapacity, int batchSize, ScheduledExecutorService executor) {
        this(sink, queueCapacity, batchSize, executor, MIN_BACKOFF_MILLIS, SHUTDOWN_FLUSH_MILLIS, null);
    }

    /** Ручная сборка (тесты): своя пауза повтора, своё время на слив при остановке и свой буфер на диске. */
    UserActivityWriter(UserActivityEventSink sink, int queueCapacity, int batchSize, ScheduledExecutorService executor,
                       long minBackoffMillis, long shutdownFlushMillis, Path spoolDirectory) {
        this.sink = sink;
        this.batchSize = Math.max(1, batchSize);
        this.capacity = Math.max(100, queueCapacity);
        this.buffer = new ArrayBlockingQueue<>(capacity);
        this.executor = executor;
        this.minBackoffMillis = Math.max(1, Math.min(minBackoffMillis, MAX_BACKOFF_MILLIS));
        this.backoffMillis = this.minBackoffMillis;
        this.shutdownFlushMillis = Math.max(0, shutdownFlushMillis);
        this.spoolDirectory = spoolDirectory;
    }

    private static Path spoolDirectory(String spoolDir) {
        return spoolDir == null || spoolDir.isBlank() ? null : Path.of(spoolDir);
    }

    /** Подписывает на итоги сбоя доставки: один отчёт, когда сбой закончился. */
    public void addDeliveryListener(Consumer<DeliveryReport> listener) {
        deliveryListeners.add(listener);
    }

    @Override
    public void start() {
        replaySpool();
        running = true;
    }

    /** События, выгруженные на диск при прошлой остановке, записываются одними из первых. */
    void replaySpool() {
        if (spoolDirectory == null) {
            return;
        }
        // каталог мог ещё не быть создан: выгруженного в нём нет
        if (!Files.isDirectory(spoolDirectory)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> listed = Files.list(spoolDirectory)) {
            files = listed.filter(this::isSpoolFile).sorted(Comparator.naturalOrder()).toList();
        } catch (IOException | RuntimeException listingFailure) {
            log.warn("user_activity_spool_replay_failed dir={}", spoolDirectory, listingFailure);
            return;
        }
        boolean replayed = false;
        for (Path file : files) {
            try {
                List<UserActivityEvent> events = new ArrayList<>();
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (!line.isBlank()) {
                        events.add(UserActivityEventJson.read(line));
                    }
                }
                Instant spilledAt = Files.getLastModifiedTime(file).toInstant();
                Files.deleteIfExists(file);
                if (!events.isEmpty()) {
                    // выгруженное записывается раньше того, что пришло после старта
                    retry.addLast(events);
                    noteReplay(spilledAt, events.size());
                    replayed = true;
                }
            } catch (IOException | RuntimeException replayFailure) {
                // повреждённый пакет не должен останавливать повтор остальных
                log.error("user_activity_spool_corrupt file={}", file, replayFailure);
                quarantine(file);
            }
        }
        if (replayed) {
            log.info("user_activity_spool_replayed events={}", retrySize());
            scheduleFlush(0);
        }
    }

    public void enqueue(UserActivityEventEntity event) {
        if (stopped) {
            // нить записи уже не работает: событие пишется здесь же либо выгружается на диск
            List<UserActivityEvent> contract = List.of(UserActivityEventMapper.toContract(event));
            if (!attempt(contract, true)) {
                spill(drainRetries(), Integer.MAX_VALUE);
            }
        } else if (buffer.offer(event)) {
            scheduleFlush(0);
        } else {
            appendNow(event);
        }
    }

    /** Синхронно в вызывающей нити — для событий, которые обязаны пережить откат бизнес-операции. */
    public void appendNow(UserActivityEventEntity event) {
        if (!attempt(List.of(UserActivityEventMapper.toContract(event)), true)) {
            // вызывающая нить не ждёт: событие уже в очереди повтора, запись продолжит нить писателя
            scheduleFlush(backoffMillis);
        }
    }

    /** Сколько событий не удалось записать с первого раза. */
    public long failedCount() {
        return failedCount.get();
    }

    /** События, потерянные с момента запуска: переполнили буфер повтора либо не записались при остановке. */
    public long lostCount() {
        return lostCount.get();
    }

    /** События, ждущие хранилища: в очереди повтора или в буфере записи. */
    public int pendingCount() {
        return retrySize() + buffer.size();
    }

    /** True, пока хранилище не принимает события и накопленное ждёт повтора. */
    public boolean deliveryFailing() {
        return !retry.isEmpty();
    }

    private void scheduleFlush(long delayMillis) {
        if (!flushScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.schedule(this::flush, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            // нить записи останавливается: вызывающая нить сама делает один заход и выгружает остаток
            flushScheduled.set(false);
            flushOnce();
        }
    }

    private void flush() {
        // события, уже лежавшие в буфере к началу слива, ждали сбоя; пришедшие после — нет
        int waitingSinceFailure = buffer.size();
        try {
            replayRetries();
            boolean delayedByEpisode = episode != null;
            if (retry.isEmpty()) {
                List<UserActivityEventEntity> batch = new ArrayList<>(batchSize);
                while (buffer.drainTo(batch, batchSize) > 0) {
                    if (attempt(contracts(batch), true) && delayedByEpisode) {
                        noteDelayed(Math.min(batch.size(), waitingSinceFailure));
                    }
                    waitingSinceFailure = Math.max(0, waitingSinceFailure - batch.size());
                    batch.clear();
                    if (!retry.isEmpty()) {
                        break;
                    }
                }
            }
        } finally {
            flushScheduled.set(false);
            // событие могло прийти между последним забором и сбросом флага — сливаем остаток
            if (!retry.isEmpty()) {
                scheduleFlush(backoffMillis);
            } else if (!buffer.isEmpty()) {
                scheduleFlush(0);
            } else {
                reportRecovered();
            }
        }
    }

    /**
     * Один синхронный заход без планирования следующего: не принятые батчи уходят в буфер
     * на диске. Так событие не остаётся в очереди, которую уже некому разгрести.
     */
    private void flushOnce() {
        replayRetries();
        List<UserActivityEvent> rest = contracts(drainBuffer());
        // очередь повтора не пуста — буфер не записываем: без повтора он не встанет на место
        boolean attempted = retry.isEmpty() && !rest.isEmpty();
        if (attempted) {
            attempt(rest, true);
        }
        if (retry.isEmpty()) {
            reportRecovered();
            return;
        }
        // после неудачной попытки батч уже стоит в очереди повтора (либо потерян) — второй раз его не берём
        List<UserActivityEvent> undelivered = drainRetries();
        if (!attempted) {
            undelivered.addAll(rest);
        }
        spill(undelivered, undelivered.size() - rest.size());
    }

    /** Повторяет не принятые батчи по порядку; первый же отказ останавливает до следующего повтора. */
    private void replayRetries() {
        while (!retry.isEmpty()) {
            List<UserActivityEvent> batch = retry.peekFirst();
            if (batch == null || batch.isEmpty()) {
                retry.pollFirst();
            } else if (attempt(batch, false)) {
                retry.pollFirst();
            } else {
                return;
            }
        }
    }

    /**
     * Отдаёт батч адаптеру. Отказ не считается потерей, пока в буфере повтора есть место:
     * батч встаёт в очередь и повторяется с растущей паузой.
     *
     * @param firstDelivery true, пока батч не стоит в очереди повтора: отказ считается в счётчике
     *                      «не записано с первого раза» и ставит батч в очередь либо теряет его
     */
    private boolean attempt(List<UserActivityEvent> events, boolean firstDelivery) {
        if (events.isEmpty()) {
            return true;
        }
        try {
            sink.append(events);
            if (retry.isEmpty()) {
                backoffMillis = minBackoffMillis;
            }
            return true;
        } catch (RuntimeException storeFailure) {
            boolean lost = firstDelivery && retrySize() + events.size() > capacity;
            boolean opened = noteFailure(events.size(), storeFailure, firstDelivery, lost);
            if (lost) {
                lostCount.addAndGet(events.size());
                // буфер повтора полон: событие теряется, и это видно в отчёте о сбое
                log.error("user_activity_events_lost reason=retry_buffer_full events={}", events.size(), storeFailure);
            } else if (firstDelivery) {
                retry.addLast(events);
            }
            if (opened) {
                log.warn("user_activity_write_failed events={} firstAction={}", events.size(),
                        events.get(0).action(), storeFailure);
            } else {
                log.warn("user_activity_write_still_failing events={} error={}", events.size(),
                        message(storeFailure));
            }
            backoffMillis = Math.min(Math.max(backoffMillis, minBackoffMillis) * 2, MAX_BACKOFF_MILLIS);
            return false;
        }
    }

    private List<UserActivityEvent> drainRetries() {
        List<UserActivityEvent> pending = new ArrayList<>();
        retry.forEach(pending::addAll);
        retry.clear();
        return pending;
    }

    private List<UserActivityEventEntity> drainBuffer() {
        List<UserActivityEventEntity> rest = new ArrayList<>();
        buffer.drainTo(rest);
        return rest;
    }

    private int retrySize() {
        int size = 0;
        for (List<UserActivityEvent> batch : retry) {
            size += batch.size();
        }
        return size;
    }

    /** Открывает сбой первым отказом; true, если это первый отказ серии. */
    private synchronized boolean noteFailure(int events, RuntimeException cause, boolean firstDelivery, boolean lost) {
        boolean opened = episode == null;
        if (opened) {
            episode = new FailureEpisode(Instant.now(), message(cause));
        }
        if (firstDelivery) {
            failedCount.addAndGet(events);
            episode.failedBatches++;
            if (lost) {
                episode.lost += events;
            } else {
                episode.delayed += events;
            }
        }
        episode.lastError = message(cause);
        return opened;
    }

    /** Выгруженный до остановки пакет считается серией сбоев, которая завершится его записью. */
    private synchronized void noteReplay(Instant spilledAt, int events) {
        if (episode == null) {
            episode = new FailureEpisode(spilledAt, SPOOLED_BEFORE_RESTART);
        }
        episode.failedBatches++;
        episode.delayed += events;
    }

    private synchronized void noteDelayed(int events) {
        if (episode != null) {
            episode.delayed += events;
        }
    }

    private synchronized void reportRecovered() {
        FailureEpisode finished = episode;
        if (finished == null || !retry.isEmpty() || !buffer.isEmpty()) {
            return;
        }
        episode = null;
        DeliveryReport report = new DeliveryReport(finished.firstFailureAt, Instant.now(), finished.failedBatches,
                finished.delayed, finished.lost, finished.lastError);
        for (Consumer<DeliveryReport> listener : deliveryListeners) {
            try {
                listener.accept(report);
            } catch (RuntimeException listenerFailure) {
                log.warn("user_activity_delivery_report_failed", listenerFailure);
            }
        }
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void stop() {
        shutdown();
        running = false;
    }

    void shutdown() {
        stopped = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_THREAD_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        // корректная остановка не теряет очередь: дописываем то, чего нить не успела
        flushBeforeShutdown();
    }

    /** С повторами в пределах отведённого времени: сначала не принятые батчи, затем остаток буфера. */
    private void flushBeforeShutdown() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(shutdownFlushMillis);
        while (true) {
            replayRetries();
            if (retry.isEmpty()) {
                List<UserActivityEvent> rest = contracts(drainBuffer());
                // при отказе батч уже стоит в очереди повтора либо потерян
                if (!rest.isEmpty()) {
                    attempt(rest, true);
                }
                if (retry.isEmpty()) {
                    reportRecovered();
                    return;
                }
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            try {
                Thread.sleep(SHUTDOWN_RETRY_PAUSE_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        List<UserActivityEvent> undelivered = drainRetries();
        int fromRetries = undelivered.size();
        undelivered.addAll(contracts(drainBuffer()));
        spill(undelivered, fromRetries);
    }

    /**
     * Закрывает серию сбоя выгрузкой не доставленного в локальный буфер на диске — его прочитает
     * следующий старт и сообщит итог как задержку. Без буфера события теряются: итог серии
     * сообщается слушателям здесь же, а не при следующем старте, которого у серии уже нет.
     *
     * @param fromRetries сколько из {@code events} уже сосчитано в отчёте серии как задержанные
     */
    private void spill(List<UserActivityEvent> events, int fromRetries) {
        FailureEpisode finished;
        synchronized (this) {
            finished = episode;
            // серия закрыта: при повторе её итог сообщит запись выгруженного при следующем старте
            episode = null;
        }
        if (events.isEmpty()) {
            return;
        }
        if (spoolDirectory == null) {
            lostCount.addAndGet(events.size());
            log.error("user_activity_events_lost reason=no_spool_dir events={} earlier_lost={}",
                    events.size(), finished == null ? 0 : finished.lost);
            if (finished != null) {
                closeAsLost(finished, events.size(), Math.min(fromRetries, events.size()));
            }
            return;
        }
        Path target = spoolDirectory.resolve(SPOOL_PREFIX + System.currentTimeMillis() + "-" + UUID.randomUUID() + SPOOL_SUFFIX);
        try {
            Files.createDirectories(spoolDirectory);
            StringBuilder body = new StringBuilder();
            for (UserActivityEvent event : events) {
                body.append(UserActivityEventJson.write(event)).append('\n');
            }
            // пакет появляется под своим именем только целиком: недописанный временный файл повтор не читает
            Path temporary = Path.of(target + SPOOL_TEMP_SUFFIX);
            Files.writeString(temporary, body, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            log.warn("user_activity_spooled file={} events={} earlier_lost={}", target.getFileName(), events.size(),
                    finished == null ? 0 : finished.lost);
        } catch (IOException | RuntimeException spillFailure) {
            lostCount.addAndGet(events.size());
            log.error("user_activity_events_lost reason=spool_failed events={} earlier_lost={}", events.size(),
                    finished == null ? 0 : finished.lost, spillFailure);
        }
    }

    /**
     * Серия закончилась остановкой, а не восстановлением: не доставленное сосчитано потерянным,
     * задержанными остаются только те, что дописаны повтором до остановки.
     */
    private void closeAsLost(FailureEpisode finished, int undelivered, int delayedAmongThem) {
        if (closing) {
            // сам отчёт не принят и выгружен: его потеря не открывает новую серию
            return;
        }
        closing = true;
        try {
            DeliveryReport report = new DeliveryReport(finished.firstFailureAt, Instant.now(), finished.failedBatches,
                    finished.delayed - delayedAmongThem, finished.lost + undelivered, finished.lastError);
            for (Consumer<DeliveryReport> listener : deliveryListeners) {
                try {
                    listener.accept(report);
                } catch (RuntimeException listenerFailure) {
                    log.warn("user_activity_delivery_report_failed", listenerFailure);
                }
            }
        } finally {
            closing = false;
            synchronized (this) {
                episode = null;
            }
        }
    }

    private void quarantine(Path file) {
        try {
            Files.move(file, Path.of(file + SPOOL_CORRUPT_SUFFIX), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException untouched) {
            log.error("user_activity_spool_quarantine_failed file={}", file, untouched);
        }
    }

    private boolean isSpoolFile(Path file) {
        String name = file.getFileName().toString();
        return name.startsWith(SPOOL_PREFIX) && name.endsWith(SPOOL_SUFFIX);
    }

    private static List<UserActivityEvent> contracts(List<UserActivityEventEntity> events) {
        return events.stream().map(UserActivityEventMapper::toContract).toList();
    }

    private static String message(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    private static final class FailureEpisode {
        private final Instant firstFailureAt;
        private int failedBatches;
        private int delayed;
        private int lost;
        private String lastError;

        private FailureEpisode(Instant firstFailureAt, String lastError) {
            this.firstFailureAt = firstFailureAt;
            this.lastError = lastError;
        }
    }

    /**
     * Итоги сбоя доставки: сколько записей не было принято с первого раза, сколько из них
     * в итоге доставлено с задержкой и сколько потеряно.
     */
    public record DeliveryReport(Instant firstFailureAt, Instant recoveredAt, int failedBatches,
                                 int delayedEvents, int lostEvents, String lastError) {
    }
}

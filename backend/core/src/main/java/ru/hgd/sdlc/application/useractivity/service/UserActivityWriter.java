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
import java.nio.file.FileAlreadyExistsException;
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
import java.util.concurrent.atomic.AtomicInteger;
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
 * в локальный буфер на диске (если он задан) и записывается при следующем старте. Файл выгрузки
 * живёт, пока хранилище не примет прочитанные из него события: жёсткий останов до того оставляет
 * их на диске, а не только в памяти (вставка идемпотентна по идентификатору — повтор дублей не даёт).
 * <p>
 * Повтор выгруженного идёт при старте, когда все бины уже созданы: иначе отчёт о повторе
 * уходит раньше, чем на него подпишется {@link AuditDeliveryReporter}.
 * <p>
 * Батч, который хранилище отвергает по содержимому ({@link UserActivityEventSink.RejectedBatchException}),
 * не ждёт восстановления: после второго такого отвержений он делится пополам, принятые части
 * записываются, и так до отдельного события. Одиночное событие, отвергнутое тогда, как другое
 * хранилище только что приняло, — «яд»: оно уходит в карантин (файл в каталоге выгрузки, иначе —
 * строка в журнале приложения) и называется в отчёте о доставке. Пока хранилище не принимает
 * ничего, в карантин не уходит ничего: это отказ, а не «яд», и он лечится ожиданием.
 */
@Component
public class UserActivityWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(UserActivityWriter.class);
    /** Запас фаз под веб-сервером и его graceful shutdown. */
    private static final int WEB_SERVER_PHASE_SPAN = 4_096;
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
    /** Скольких отвержений одного батча по содержимому хватает, чтобы делить его на части. */
    private static final int ISOLATION_AFTER_REJECTIONS = 2;
    private static final String QUARANTINE_DIRECTORY = "quarantine";
    private static final String QUARANTINE_PREFIX = "user-activity-quarantine-";
    /** Скольких отбракованных событий отчёт называет поимённо; остальные входят в число потерянных. */
    private static final int QUARANTINE_LIMIT = 50;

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
    private final ConcurrentLinkedDeque<Batch> retry = new ConcurrentLinkedDeque<>();
    private final List<Consumer<DeliveryReport>> deliveryListeners = new CopyOnWriteArrayList<>();
    private final List<StoreListener> storeListeners = new CopyOnWriteArrayList<>();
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

    /** Подписывает на доступность самого хранилища: каждый отказ записи и возвращение записи. */
    public void addStoreListener(StoreListener listener) {
        storeListeners.add(listener);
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
                if (!events.isEmpty()) {
                    // выгруженное записывается раньше того, что пришло после старта; файл удаляется,
                    // когда хранилище примет батч: до того события остаются и на диске
                    retry.addLast(new Batch(events, new SpoolFile(file)));
                    noteReplay(spilledAt, events.size());
                    replayed = true;
                } else {
                    Files.deleteIfExists(file);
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
                List<UserActivityEventEntity> taken = new ArrayList<>(batchSize);
                while (buffer.drainTo(taken, batchSize) > 0) {
                    List<UserActivityEventEntity> batch = new ArrayList<>(taken);
                    taken.clear();
                    List<UserActivityEvent> drained = null;
                    try {
                        drained = contracts(batch);
                        if (attempt(drained, true) && delayedByEpisode) {
                            noteDelayed(Math.min(batch.size(), waitingSinceFailure));
                        }
                    } catch (Error flushFailure) {
                        // батч уже выбран из буфера: попытка ловит только RuntimeException, а без возврата
                        // батч оказался бы не записан, не в очереди и не учтён
                        returnToRetry(batch, drained, flushFailure);
                        throw flushFailure;
                    }
                    waitingSinceFailure = Math.max(0, waitingSinceFailure - batch.size());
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
            try {
                attempt(rest, true);
            } catch (Error flushFailure) {
                // останов: батч возвращается в очередь и уходит в выгрузку вместе с остальным
                returnToRetry(List.of(), rest, flushFailure);
            }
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

    /**
     * Повторяет не принятые батчи по порядку; отказ доступности останавливает до следующего повтора.
     * Батч, отвергнутый по содержимому дважды, делится: принятое записывается, а одиночное
     * событие уходит в карантин — но только когда хранилище тут же приняло другое событие:
     * иначе это ещё отказ, а не «яд».
     */
    private void replayRetries() {
        while (!retry.isEmpty()) {
            Batch head = retry.peekFirst();
            if (head == null || head.events.isEmpty()) {
                retry.pollFirst();
            } else if (attempt(head, false)) {
                retry.pollFirst();
                head.accepted();
            } else if (!head.rejected) {
                return;
            } else if (head.rejections < ISOLATION_AFTER_REJECTIONS) {
                // тот же батч отвергнут снова — сразу, без паузы: такое отвержение ожиданием не лечится
            } else if (head.events.size() > 1) {
                split(head);
            } else if (storeAcceptsOtherEvents(head)) {
                retry.pollFirst();
                quarantine(head);
            } else {
                return;
            }
        }
    }

    /** Делит батч пополам: части встают на его место по порядку, файл выгрузки держат обе. */
    private void split(Batch batch) {
        retry.pollFirst();
        int middle = batch.events.size() / 2;
        if (batch.spool != null) {
            batch.spool.hold();
        }
        retry.addFirst(new Batch(new ArrayList<>(batch.events.subList(middle, batch.events.size())), batch.spool));
        retry.addFirst(new Batch(new ArrayList<>(batch.events.subList(0, middle)), batch.spool));
        log.warn("user_activity_batch_split events={} error={}", batch.events.size(), batch.lastError);
    }

    /**
     * Свидетельство, что хранилище принимает другие события: тогда отвергнутое одиночное событие —
     * «яд» само по себе. Контролем служит следующий батч очереди повтора либо батч из буфера:
     * они обогоняют подозреваемого, потому и не стоят за ним вечно.
     */
    private boolean storeAcceptsOtherEvents(Batch suspect) {
        Batch control = batchBehind(suspect);
        boolean firstDelivery = false;
        if (control == null) {
            List<UserActivityEventEntity> taken = new ArrayList<>(batchSize);
            if (buffer.drainTo(taken, batchSize) == 0) {
                return false;
            }
            control = new Batch(contracts(taken), null);
            firstDelivery = true;
        }
        if (attempt(control, firstDelivery)) {
            control.accepted();
            return true;
        }
        if (!firstDelivery) {
            // не принятый контроль уходит в хвост: в следующий раз подозреваемого сверят с другим
            retry.addLast(control);
        }
        return false;
    }

    /** Батч очереди повтора сразу за данным; null — такого нет. Батч снимается с очереди. */
    private Batch batchBehind(Batch suspect) {
        boolean behind = false;
        for (Batch batch : retry) {
            if (batch == suspect) {
                behind = true;
            } else if (behind) {
                retry.remove(batch);
                return batch;
            }
        }
        return null;
    }

    /**
     * Одиночное событие, которое хранилище отвергает по содержимому, покидает очередь: событие
     * сохраняется в файле карантина (если задан каталог выгрузки) и в журнале приложения, а отчёт
     * о доставке называет его идентификатор. Без этого оно стояло бы в голове очереди вечно.
     */
    private void quarantine(Batch batch) {
        UserActivityEvent poison = batch.events.get(0);
        batch.accepted();
        String error = batch.lastError;
        log.error("user_activity_event_quarantined id={} type={} action={} error={} event={}", poison.id(),
                poison.eventType(), poison.action(), error, UserActivityEventJson.write(poison));
        if (spoolDirectory != null && !keepInQuarantine(poison)) {
            // тот же сценарий, что и до остановки: событие уже лежит в карантине и было сосчитано тогда
            return;
        }
        lostCount.incrementAndGet();
        noteQuarantined(poison.id(), error);
    }

    /** Файл карантина с событием; false — такой файл уже есть. */
    private boolean keepInQuarantine(UserActivityEvent poison) {
        try {
            Path directory = spoolDirectory.resolve(QUARANTINE_DIRECTORY);
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(QUARANTINE_PREFIX + poison.id() + SPOOL_SUFFIX),
                    UserActivityEventJson.write(poison) + '\n', StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            return true;
        } catch (FileAlreadyExistsException before) {
            return false;
        } catch (IOException | RuntimeException failure) {
            // событие осталось в журнале приложения строкой выше
            log.error("user_activity_quarantine_write_failed id={}", poison.id(), failure);
            return true;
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
        return events.isEmpty() || attempt(new Batch(events, null), firstDelivery);
    }

    private boolean attempt(Batch batch, boolean firstDelivery) {
        List<UserActivityEvent> events = batch.events;
        if (events.isEmpty()) {
            return true;
        }
        // признак относится к этой попытке: отказ доступности после отвержения по содержимому — снова отказ
        batch.rejected = false;
        try {
            sink.append(events);
            if (retry.isEmpty()) {
                backoffMillis = minBackoffMillis;
            }
            return true;
        } catch (RuntimeException storeFailure) {
            // отказ по содержимому — не недоступность: хранилище ответило, компонент работоспособен
            boolean rejected = storeFailure instanceof UserActivityEventSink.RejectedBatchException;
            if (rejected) {
                batch.rejected = true;
                batch.rejections++;
            }
            batch.lastError = message(storeFailure);
            boolean lost = firstDelivery && retrySize() + events.size() > capacity;
            boolean opened = noteFailure(events.size(), storeFailure, firstDelivery, lost);
            if (lost) {
                lostCount.addAndGet(events.size());
                // буфер повтора полон: событие теряется, и это видно в отчёте о сбое
                log.error("user_activity_events_lost reason=retry_buffer_full events={}", events.size(), storeFailure);
            } else if (firstDelivery) {
                retry.addLast(batch);
            }
            if (opened) {
                log.warn("user_activity_write_failed events={} firstAction={}", events.size(),
                        events.get(0).action(), storeFailure);
            } else {
                log.warn("user_activity_write_still_failing events={} error={}", events.size(),
                        message(storeFailure));
            }
            // каждая не принятая запись по недоступности — отказ хранилища как компонента
            if (!rejected) {
                notifyStoreListeners(listener -> listener.storeFailed(storeFailure));
            }
            backoffMillis = Math.min(Math.max(backoffMillis, minBackoffMillis) * 2, MAX_BACKOFF_MILLIS);
            return false;
        }
    }

    /**
     * Батч, выбранный из буфера, возвращается в очередь повтора после ошибки уровня {@link Error}
     * (попытка ловит только {@link RuntimeException}): иначе он не записан, не в очереди и не учтён.
     * Если батч не удалось даже перевести в контракт, он потерян и сосчитан.
     */
    private void returnToRetry(List<UserActivityEventEntity> taken, List<UserActivityEvent> drained, Error failure) {
        int events = drained == null ? taken.size() : drained.size();
        log.error("user_activity_flush_failed events={}", events, failure);
        if (drained == null) {
            lostCount.addAndGet(events);
            return;
        }
        retry.addLast(new Batch(drained, null));
        noteFailure(events, new IllegalStateException("flush failed: " + failure, failure), true, false);
    }

    /** Не принятые батчи, которых нет на диске: выгруженные остаются в своих файлах до следующего старта. */
    private List<UserActivityEvent> drainRetries() {
        List<UserActivityEvent> pending = new ArrayList<>();
        for (Batch batch : retry) {
            if (batch.spool == null) {
                pending.addAll(batch.events);
            }
        }
        retry.removeIf(batch -> batch.spool == null);
        return pending;
    }

    private List<UserActivityEventEntity> drainBuffer() {
        List<UserActivityEventEntity> rest = new ArrayList<>();
        buffer.drainTo(rest);
        return rest;
    }

    private int retrySize() {
        int size = 0;
        for (Batch batch : retry) {
            size += batch.events.size();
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

    /** Отбракованное событие — потеря: из задержанных оно переходит в потерянные и называется в отчёте. */
    private synchronized void noteQuarantined(UUID id, String error) {
        if (episode == null) {
            episode = new FailureEpisode(Instant.now(), error);
        }
        if (episode.delayed > 0) {
            episode.delayed--;
        }
        episode.lost++;
        episode.lastError = error;
        if (episode.quarantined.size() < QUARANTINE_LIMIT) {
            episode.quarantined.add(id);
        }
    }

    private synchronized void reportRecovered() {
        FailureEpisode finished = episode;
        if (finished == null || !retry.isEmpty() || !buffer.isEmpty()) {
            return;
        }
        episode = null;
        DeliveryReport report = new DeliveryReport(finished.firstFailureAt, Instant.now(), finished.failedBatches,
                finished.delayed, finished.lost, finished.lastError, finished.quarantined);
        for (Consumer<DeliveryReport> listener : deliveryListeners) {
            try {
                listener.accept(report);
            } catch (RuntimeException listenerFailure) {
                log.warn("user_activity_delivery_report_failed", listenerFailure);
            }
        }
        // хранилище снова принимает запись — недоступность самого журнала закончилась
        notifyStoreListeners(StoreListener::storeRecovered);
    }

    private void notifyStoreListeners(Consumer<StoreListener> notification) {
        for (StoreListener listener : storeListeners) {
            try {
                notification.accept(listener);
            } catch (RuntimeException listenerFailure) {
                log.warn("user_activity_store_listener_failed", listenerFailure);
            }
        }
    }

    /**
     * Фаза ниже фаз веб-сервера (в Spring Boot 3.3 его запуск — {@code MAX - 2048}, graceful
     * shutdown — {@code MAX - 1024}): писатель стартует раньше приёма запросов, так что выгруженное
     * при прошлой остановке записывается первым, и останавливается после graceful shutdown — события
     * последних запросов уходят в очередь писателя, а не пишутся в нитях запросов.
     */
    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE - WEB_SERVER_PHASE_SPAN;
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
                    try {
                        attempt(rest, true);
                    } catch (Error flushFailure) {
                        // останов: батч возвращается в очередь — дальше его ждёт выгрузка на диск
                        returnToRetry(List.of(), rest, flushFailure);
                    }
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
            // потеря та же, что без каталога выгрузки: слушатели узнают о ней здесь же
            if (finished != null) {
                closeAsLost(finished, events.size(), Math.min(fromRetries, events.size()));
            }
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
                    finished.delayed - delayedAmongThem, finished.lost + undelivered, finished.lastError,
                    finished.quarantined);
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

    /** Батч в очереди повтора; прочитанный из файла выгрузки держит этот файл, пока не принят. */
    private static final class Batch {
        private final List<UserActivityEvent> events;
        /** null — батч не выгружен на диск. */
        private final SpoolFile spool;
        /** Сколько раз хранилище отвергло батч по содержимому (накопительно), отвергнут ли он в последней попытке и её текст. */
        private int rejections;
        private boolean rejected;
        private String lastError;

        private Batch(List<UserActivityEvent> events, SpoolFile spool) {
            this.events = events;
            this.spool = spool;
        }

        /** Батч принят хранилищем: свой файл выгрузки больше не нужен. */
        private void accepted() {
            if (spool != null) {
                spool.release();
            }
        }
    }

    /** Файл выгрузки, из которого прочитаны ожидающие батчи: удаляется, когда последний из них принят. */
    private static final class SpoolFile {
        private final Path path;
        private final AtomicInteger pending = new AtomicInteger(1);

        private SpoolFile(Path path) {
            this.path = path;
        }

        /** Файл держит ещё один батч (деление: обе части прочитаны из него). */
        private void hold() {
            pending.incrementAndGet();
        }

        private void release() {
            if (pending.decrementAndGet() > 0) {
                return;
            }
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException deletionFailure) {
                // файл останется до следующего старта и будет прочитан заново: повтор доставки дублей не даёт
                log.warn("user_activity_spool_delete_failed file={}", path, deletionFailure);
            }
        }
    }

    private static final class FailureEpisode {
        private final Instant firstFailureAt;
        private int failedBatches;
        private int delayed;
        private int lost;
        private String lastError;
        /** Отбракованные события серии, поимённо — до предела отчёта. */
        private final List<UUID> quarantined = new ArrayList<>();

        private FailureEpisode(Instant firstFailureAt, String lastError) {
            this.firstFailureAt = firstFailureAt;
            this.lastError = lastError;
        }
    }

    /**
     * Доступность хранилища как компонента платформы. Отказ приходит на каждую не принятую запись,
     * возвращение — один раз, когда хранилище снова приняло всё накопленное; серия, закрытая
     * остановкой без восстановления, возвращением не считается.
     */
    public interface StoreListener {
        void storeFailed(RuntimeException cause);

        void storeRecovered();
    }

    /**
     * Итоги сбоя доставки: сколько записей не было принято с первого раза, сколько из них
     * в итоге доставлено с задержкой и сколько потеряно; отбракованные хранилищем события
     * входят в потерянные и называются по идентификатору.
     */
    public record DeliveryReport(Instant firstFailureAt, Instant recoveredAt, int failedBatches,
                                 int delayedEvents, int lostEvents, String lastError, List<UUID> quarantinedEvents) {

        public DeliveryReport(Instant firstFailureAt, Instant recoveredAt, int failedBatches, int delayedEvents,
                              int lostEvents, String lastError) {
            this(firstFailureAt, recoveredAt, failedBatches, delayedEvents, lostEvents, lastError, List.of());
        }

        public DeliveryReport {
            quarantinedEvents = quarantinedEvents == null ? List.of() : List.copyOf(quarantinedEvents);
        }
    }
}

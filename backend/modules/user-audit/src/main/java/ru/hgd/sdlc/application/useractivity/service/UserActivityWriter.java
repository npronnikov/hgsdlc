package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.concurrent.locks.ReentrantLock;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.service.AuditMetrics;

/**
 * Асинхронная запись событий после коммита: одна выделенная нить, ограниченный буфер и адаптер
 * хранилища за портом {@link UserActivityEventSink}. Пока нить занята, события копятся и уходят
 * одним батчем: под нагрузкой одна транзакция (или один набор сообщений) на батч, а не на событие.
 * <p>
 * Отказ хранилища не теряет событие сразу: батч остаётся в очереди повтора и повторяется с
 * растущей паузой, пока хранилище не примет его; итоги сбоя сообщает слушателям
 * ({@link DeliveryReport}). Восстановление не ждёт конца паузы: событие, пришедшее после отказа,
 * проверяет хранилище не позднее секунды — иначе всё новое ждало бы до минуты за одним батчем.
 * <p>
 * Нить вызова никогда не обращается к хранилищу и не ждёт записи: событие ставится в буфер без
 * ожидания, а при переполнении теряется сосчитанным ({@code queue_full}). При остановке очередь
 * сливается в нити остановки в пределах отведённого времени, порциями не больше {@code batch-max-size};
 * что не принято до его конца — теряется, сосчитывается и входит в итог серии как потеря.
 * <p>
 * Очередью повторов и состоянием доставки владеет одна нить: нить писателя, а с началом остановки —
 * останавливающая, и только выпустив первую. Приёмник в нити писателя может не реагировать на
 * прерывание, и остановка не пишет, пока та не вышла из записи: две нити с одной очередью писали бы
 * одно и то же дважды и расходились бы в счётчиках. Не дождавшись владения, остановка считается
 * некорректной: очередь не трогается, а метка состояния остаётся свидетелем для следующего запуска.
 * <p>
 * Дискового буфера нет: потеря названа по типам в журнале приложения и поимённо — итогом серии
 * ({@link DeliveryReport}), событием журнала. Само падение узнаёт {@link DeliveryStateMarker}:
 * метка запуска, снятая корректной остановкой.
 * <p>
 * Батч, который хранилище отвергает по содержимому ({@link UserActivityEventSink.RejectedBatchException}),
 * не ждёт восстановления: после второго такого отвержения он делится пополам, принятые части
 * записываются, и так до отдельного события. Одиночное событие, отвергнутое тогда, как другое
 * хранилище только что приняло, — «яд»: оно уходит в карантин (строка в журнале приложения)
 * и называется в отчёте о доставке. Пока хранилище не принимает ничего, в карантин не уходит
 * ничего: это отказ, а не «яд», и он лечится ожиданием.
 */
@Component
public class UserActivityWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(UserActivityWriter.class);
    /** Запас фаз под веб-сервером и его graceful shutdown. */
    private static final int WEB_SERVER_PHASE_SPAN = 4_096;
    /** Строка журнала приложения о потоке событий — не чаще раза в интервал. */
    private static final long ARRIVALS_LOG_INTERVAL_MILLIS = 60_000;
    private static final String LOSS_SHUTDOWN = "shutdown";
    private static final String LOSS_RETRY_BUFFER_FULL = "retry_buffer_full";
    private static final String LOSS_NO_CONTRACT = "no_contract";
    private static final String LOSS_QUEUE_FULL = "queue_full";

    /** Серия закончилась тем, что хранилище снова приняло всё накопленное. */
    static final String REASON_RECOVERED = "store_recovered";
    /** Серия закончилась остановкой без восстановления. */
    static final String REASON_SHUTDOWN = "shutdown";
    /** Прошлый запуск не остановился: что ждало хранилища в момент его гибели, неизвестно. */
    static final String REASON_UNCLEAN_SHUTDOWN = "unclean_shutdown";

    private final UserActivityEventSink sink;
    private final BlockingQueue<UserActivityEventEntity> buffer;
    private final ScheduledExecutorService executor;
    private final int batchSize;
    private final int capacity;
    private final long minBackoffMillis;
    private final long shutdownFlushMillis;
    /** Период проверки повтора — не чаще паузы повтора и не реже секунды. */
    private final long retryTickMillis;
    private final DeliveryStateMarker marker;
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    /** Счётчик пришедших событий: изменившийся с прошлого захода — повод проверить хранилище, не дожидаясь паузы. */
    private final AtomicLong arrivals = new AtomicLong();
    private volatile long arrivalsAtLastAttempt;
    private volatile long lastAttemptNanos;
    private volatile long lastStillFailingLogNanos;
    /** Пришедшие на момент прошлой строки о потоке событий и момент этой строки: строка считает разницу. */
    private final AtomicLong arrivalsReported = new AtomicLong();
    private final AtomicBoolean reportingArrivals = new AtomicBoolean();
    private volatile long arrivalsReportedAtNanos;
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong lostCount = new AtomicLong();
    private final AtomicLong droppedCount = new AtomicLong();
    /** Итоги сбоёв, чьё событие хранилище ещё не приняло: их хранит метка состояния до записи события. */
    private final Map<UUID, DeliveryReport> undeliveredReports = new ConcurrentHashMap<>();
    /** Итоги раздаются при старте: их запись не ждёт нить старта. */
    private volatile boolean handingOver;
    /** Метрики журнала: захват, потеря, очередь и доставка; без реестра метрик — без операции. */
    private AuditMetrics metrics = new AuditMetrics();

    /** Батчи, которые хранилище не приняло, — в порядке поступления. */
    private final ConcurrentLinkedDeque<Batch> retry = new ConcurrentLinkedDeque<>();
    /** Пришедшие после остановки писателя события: их допишет (или потеряет) нить остановки, не нить вызова. */
    private final ConcurrentLinkedQueue<UserActivityEvent> late = new ConcurrentLinkedQueue<>();
    private final Object lateLock = new Object();
    /** Владелец очереди повторов и состояния доставки: нить писателя, а с началом остановки — останавливающая. */
    private final ReentrantLock owner = new ReentrantLock();
    /** Когда каждое ждущее событие встало в очередь: от этого времени считается доставка и возраст очереди. */
    private final Map<UUID, Long> enqueuedAt = new ConcurrentHashMap<>();
    private final List<Consumer<DeliveryReport>> deliveryListeners = new CopyOnWriteArrayList<>();
    private final List<StoreListener> storeListeners = new CopyOnWriteArrayList<>();
    private volatile long backoffMillis;
    /** Текущий сбой доставки; null — хранилище принимает события. */
    private volatile FailureEpisode episode;
    private volatile boolean stopped;
    /** Остановка закончилась: пришедшее после неё в нити вызова не пишется, а теряется сосчитанным. */
    private volatile boolean shutdownFinished;
    private Thread stoppingThread;
    private volatile boolean running;
    /** Идёт отчёт о закрытой серии: потеря самого отчёта не должна открыть новую серию теми же событиями. */
    private volatile boolean closing;
    /** Приёмник для метрик: {@code jdbc} или {@code kafka}. */
    private volatile String sinkName = "jdbc";
    private long arrivalsLogIntervalMillis = ARRIVALS_LOG_INTERVAL_MILLIS;
    /** Сколько остановка ждёт, пока нить писателя выпустит очередь: её приёмник может не реагировать на прерывание. */
    private long shutdownThreadWaitMillis = AuditJournalDefaults.Writer.SHUTDOWN_THREAD_WAIT_MILLIS;

    @Autowired
    public UserActivityWriter(UserActivityEventSink sink, AuditUserActivityProperties properties) {
        this(sink, properties.getQueueCapacity(), properties.getBatchMaxSize(), Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "user-activity-writer");
            thread.setDaemon(true);
            return thread;
        }), AuditJournalDefaults.Writer.MIN_BACKOFF_MILLIS, properties.getShutdownFlushMillis(),
                DeliveryStateMarker.open(properties.getStateDir(), properties.getSourceNode()));
        this.sinkName = properties.getSink().name().toLowerCase(java.util.Locale.ROOT);
    }

    UserActivityWriter(UserActivityEventSink sink, int queueCapacity, int batchSize, ScheduledExecutorService executor) {
        this(sink, queueCapacity, batchSize, executor, AuditJournalDefaults.Writer.MIN_BACKOFF_MILLIS, AuditJournalDefaults.Writer.SHUTDOWN_FLUSH_MILLIS, null);
    }

    /** Ручная сборка (тесты): своя пауза повтора и своё время на слив при остановке. */
    UserActivityWriter(UserActivityEventSink sink, int queueCapacity, int batchSize, ScheduledExecutorService executor,
                       long minBackoffMillis, long shutdownFlushMillis) {
        this(sink, queueCapacity, batchSize, executor, minBackoffMillis, shutdownFlushMillis, null);
    }

    private UserActivityWriter(UserActivityEventSink sink, int queueCapacity, int batchSize,
                               ScheduledExecutorService executor, long minBackoffMillis, long shutdownFlushMillis,
                               DeliveryStateMarker marker) {
        this.sink = sink;
        this.batchSize = Math.max(1, batchSize);
        this.capacity = Math.max(100, queueCapacity);
        this.buffer = new ArrayBlockingQueue<>(capacity);
        this.executor = executor;
        this.minBackoffMillis = Math.max(1, Math.min(minBackoffMillis, AuditJournalDefaults.Writer.MAX_BACKOFF_MILLIS));
        this.retryTickMillis = Math.min(this.minBackoffMillis, AuditJournalDefaults.Writer.RETRY_TICK_MILLIS);
        this.backoffMillis = this.minBackoffMillis;
        this.shutdownFlushMillis = Math.max(0, shutdownFlushMillis);
        this.marker = marker != null ? marker : DeliveryStateMarker.open(null, null);
        // первая строка о потоке событий — не раньше интервала от запуска
        this.arrivalsReportedAtNanos = System.nanoTime();
    }

    /** Метка состояния на диске (тесты ручной сборки). */
    UserActivityWriter stateMarker(String stateDir, String node) {
        return new UserActivityWriter(sink, capacity, batchSize, executor, minBackoffMillis, shutdownFlushMillis,
                DeliveryStateMarker.open(stateDir, node));
    }

    /** Интервал строки о потоке событий (тесты ручной сборки). */
    UserActivityWriter arrivalsLogIntervalMillis(long millis) {
        this.arrivalsLogIntervalMillis = Math.max(0, millis);
        return this;
    }

    /** Сколько остановка ждёт нить писателя (тесты ручной сборки). */
    UserActivityWriter shutdownThreadWaitMillis(long millis) {
        this.shutdownThreadWaitMillis = Math.max(0, millis);
        return this;
    }

    @Autowired(required = false)
    void metrics(AuditMetrics metrics) {
        this.metrics = metrics;
        // заполнение и вместимость — по каждой очереди в отдельности: вместе они не сравнимы с одной вместимостью
        metrics.queue(buffer::size, this::retrySize, late::size, () -> capacity, this::oldestPendingSeconds);
    }

    /** Возраст самого раннего ждущего события в секундах; 0 — ничего не ждёт. */
    long oldestPendingSeconds() {
        long oldest = Long.MAX_VALUE;
        for (long enqueued : enqueuedAt.values()) {
            oldest = Math.min(oldest, enqueued);
        }
        return oldest == Long.MAX_VALUE ? 0 : Math.max(0, TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - oldest));
    }

    /** Хранилище снова доступно (открылось после старта): ждущие события уходят сразу, не дожидаясь паузы повтора. */
    public void storeAvailable() {
        backoffMillis = minBackoffMillis;
        lastAttemptNanos = 0;
        if (!retry.isEmpty() || !buffer.isEmpty()) {
            scheduleFlush(0);
        }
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
        running = true;
        reportPreviousStop();
    }

    /** Прошлый запуск оставил метку: о его потерях журнал узнаёт первыми своими событиями. */
    private void reportPreviousStop() {
        DeliveryStateMarker.PreviousStop previous;
        try {
            previous = marker.begin();
        } catch (RuntimeException markerFailure) {
            log.warn("user_activity_state_marker_failed", LogFailures.safe(markerFailure));
            return;
        }
        // раздача итогов при старте: их запись не ждёт нить старта — у итога нет вызывающей нити
        handingOver = true;
        try {
            // сначала перенесённые итоги: они старше того, что сообщает этот запуск
            for (DeliveryReport carried : previous.reports()) {
                carry(carried);
                notifyDelivery(carried);
            }
            if (previous.kind() == DeliveryStateMarker.Kind.UNCLEAN) {
                DeliveryReport unclean = uncleanShutdown(previous);
                carry(unclean);
                notifyDelivery(unclean);
            }
        } finally {
            handingOver = false;
        }
    }

    /**
     * Итог, чьё событие хранилище ещё не приняло: он хранится в метке состояния, пока событие
     * не запишется — сейчас, повтором из очереди либо следующим запуском. Событие итога получает
     * идентификатор из содержания итога, поэтому повтор после падения между записью события и
     * снятием метки не удваивает строку в журнале.
     */
    private void carry(DeliveryReport report) {
        undeliveredReports.put(report.eventId(), report);
        marker.reportUndelivered(report);
    }

    /** Потери прошлого запуска неизвестны: известно лишь, что он не остановился и сколько событий ждало по метке. */
    private static DeliveryReport uncleanShutdown(DeliveryStateMarker.PreviousStop previous) {
        Instant first = previous.firstFailureAt() != null ? previous.firstFailureAt() : previous.startedAt();
        return new DeliveryReport(REASON_UNCLEAN_SHUTDOWN, first, Instant.now(), 0, 0, 0, true, null,
                previous.lastKnownPending(), first, Map.of(), List.of(), List.of(),
                previous.startedAt(), previous.updatedAt(), previous.lastKnownPending());
    }

    /** Ставит событие в очередь писателя; нить вызова к хранилищу не обращается и не ждёт записи. */
    public void enqueue(UserActivityEventEntity event) {
        arrivals.incrementAndGet();
        reportArrivals();
        if (stopped) {
            afterStop(event);
        } else {
            joinQueue(event);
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

    /** События, не дошедшие до очереди с момента запуска: собрать событие не удалось. */
    public long droppedCount() {
        return droppedCount.get();
    }

    /** Считает событие, которое не дошло до очереди: точка захвата не смогла собрать его. */
    public long countDropped() {
        return droppedCount.incrementAndGet();
    }

    /** События, ждущие хранилища: в очереди повтора, в буфере записи либо пришедшие после остановки писателя. */
    public int pendingCount() {
        return retrySize() + buffer.size() + late.size();
    }

    /** True, пока хранилище не принимает события и накопленное ждёт повтора. */
    public boolean deliveryFailing() {
        return !retry.isEmpty();
    }

    /** Поток событий — одним счётчиком не чаще раза в интервал: строка на событие выносила бы в журнал приложения данные событий. */
    private void reportArrivals() {
        long now = System.nanoTime();
        long reportedAt = arrivalsReportedAtNanos;
        if (now - reportedAt < TimeUnit.MILLISECONDS.toNanos(arrivalsLogIntervalMillis)
                || arrivals.get() == arrivalsReported.get()) {
            return;
        }
        if (!reportingArrivals.compareAndSet(false, true)) {
            return;
        }
        try {
            long arrived = arrivals.get();
            long reported = arrivalsReported.get();
            if (arrived == reported) {
                return;
            }
            arrivalsReported.set(arrived);
            arrivalsReportedAtNanos = now;
            log.info("user_activity_events_received events={} interval_ms={}", arrived - reported,
                    TimeUnit.NANOSECONDS.toMillis(now - reportedAt));
        } finally {
            reportingArrivals.set(false);
        }
    }

    /** В буфер писателя; при переполнении событие теряется сосчитанным — нить вызова к хранилищу не обращается. */
    private void joinQueue(UserActivityEventEntity event) {
        if (event.getId() != null) {
            enqueuedAt.put(event.getId(), System.nanoTime());
        }
        if (!buffer.offer(event)) {
            enqueuedAt.remove(event.getId());
            lostBeforeStore(event, LOSS_QUEUE_FULL);
            return;
        }
        if (!scheduleFlush(0) && buffer.remove(event)) {
            // писатель уже останавливается и событие не взял: кроме остановки записать его некому
            enqueuedAt.remove(event.getId());
            lostBeforeStore(event, LOSS_SHUTDOWN);
        }
    }

    /**
     * Событие потеряно до хранилища — очередью или остановкой: сосчитано и названо по типам, а в открытой
     * серии сбоя — поимённо в её итоге. Пока идёт отчёт о закрытой серии, потеря самого отчёта серией
     * не становится — её разбирает тот, кто этот отчёт выпускает.
     */
    private void lostBeforeStore(UserActivityEventEntity event, String reason) {
        lostCount.incrementAndGet();
        log.error("user_activity_events_lost reason={} events=1 by_type={}", reason, byTypeOf(List.of(event)));
        metrics.dropped(reason);
        if (closing) {
            return;
        }
        synchronized (this) {
            if (episode != null) {
                episode.lost++;
                // буферы полны: пик очереди серия видит здесь — позже ждущего за потерянным уже нет
                episode.notePending(retrySize() + buffer.size() + late.size());
                try {
                    episode.noteLost(List.of(UserActivityEventMapper.toContract(event)));
                } catch (RuntimeException unnamed) {
                    episode.noteLostType(null);
                }
            }
        }
    }

    /**
     * Писатель останавливается или остановлен. Итог серии, который записывает сама остановка, она и
     * пишет — в своей нити: кроме неё записать его некому. Прочее, пришедшее после остановки, в нити
     * вызывающего не пишется: нить остановки допишет это в своё время, а что не успеет — теряется.
     */
    private void afterStop(UserActivityEventEntity event) {
        UserActivityEvent contract;
        try {
            contract = UserActivityEventMapper.toContract(event);
        } catch (RuntimeException notAnEvent) {
            lostWithoutContract(List.of(event), notAnEvent);
            return;
        }
        if (Thread.currentThread() == stoppingThread
                && (owner.isHeldByCurrentThread() || shutdownFinished)) {
            if (!attempt(List.of(contract), true) && !closing) {
                List<UserActivityEvent> undelivered = drainRetries();
                loseUndelivered(undelivered, undelivered.size());
            }
            return;
        }
        // без владения очередью остановка не пишет: событие ждёт нити писателя вместе с прочими
        synchronized (lateLock) {
            if (!shutdownFinished && late.size() < capacity) {
                if (event.getId() != null) {
                    enqueuedAt.put(event.getId(), System.nanoTime());
                }
                late.add(contract);
                return;
            }
        }
        lostBeforeStore(event, LOSS_SHUTDOWN);
    }

    /** События, пришедшие после остановки писателя: их получает нить остановки. */
    private List<UserActivityEvent> drainLate() {
        return takeLate(Integer.MAX_VALUE);
    }

    /** До {@code limit} поздних событий, старейшими первыми. */
    private List<UserActivityEvent> takeLate(int limit) {
        synchronized (lateLock) {
            List<UserActivityEvent> taken = new ArrayList<>();
            UserActivityEvent event;
            while (taken.size() < limit && (event = late.poll()) != null) {
                taken.add(event);
            }
            return taken;
        }
    }

    /** Планирует слив; false — писатель останавливается, и остаток допишет (или потеряет) остановка. */
    private boolean scheduleFlush(long delayMillis) {
        if (!flushScheduled.compareAndSet(false, true)) {
            return true;
        }
        try {
            executor.schedule(this::flushOnWriterThread, delayMillis, TimeUnit.MILLISECONDS);
            return true;
        } catch (RejectedExecutionException writerStopped) {
            flushScheduled.set(false);
            return false;
        }
    }

    private void flushOnWriterThread() {
        // нить писателя владеет очередью, пока остановка не заберёт владение вместе с этим замком;
        // задача, оставшаяся в плановике после остановки, ничего не пишет
        owner.lock();
        try {
            if (!shutdownFinished) {
                flush();
            }
        } finally {
            owner.unlock();
        }
    }

    private void flush() {
        // события, уже лежавшие в буфере к началу слива, ждали сбоя; пришедшие после — нет
        int waitingSinceFailure = buffer.size();
        try {
            // батч ждёт своей паузы, а новых событий с прошлого захода нет: этот tick ничего не пишет
            if (!retry.isEmpty() && !retryDue()) {
                return;
            }
            replayRetries();
            boolean delayedByEpisode = episode != null;
            if (retry.isEmpty()) {
                List<UserActivityEventEntity> taken;
                while (!(taken = takeBufferPortion()).isEmpty()) {
                    List<UserActivityEvent> drained = convertible(taken);
                    // не собравшиеся в контракт уже сосчитаны потерянными: задержанными они не становятся
                    if (writePortion(drained) && delayedByEpisode && !drained.isEmpty()) {
                        noteDelayed(Math.min(drained.size(), waitingSinceFailure));
                    }
                    waitingSinceFailure = Math.max(0, waitingSinceFailure - taken.size());
                    if (!retry.isEmpty()) {
                        break;
                    }
                }
            }
        } finally {
            flushScheduled.set(false);
            // событие могло прийти между последним забором и сбросом флага — сливаем остаток
            if (!retry.isEmpty()) {
                scheduleFlush(retryTickMillis);
            } else if (!buffer.isEmpty()) {
                scheduleFlush(0);
            } else {
                reportRecovered();
            }
        }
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
            } else if (!head.rejected) {
                return;
            } else if (head.rejections < AuditJournalDefaults.Writer.ISOLATION_AFTER_REJECTIONS) {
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

    /** Делит батч пополам: части встают на его место по порядку. */
    private void split(Batch batch) {
        retry.pollFirst();
        int middle = batch.events.size() / 2;
        retry.addFirst(new Batch(new ArrayList<>(batch.events.subList(middle, batch.events.size()))));
        retry.addFirst(new Batch(new ArrayList<>(batch.events.subList(0, middle))));
        log.warn("user_activity_batch_split events={} error={}", batch.events.size(), batch.lastCode);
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
            control = new Batch(convertible(taken));
            firstDelivery = true;
        }
        if (attempt(control, firstDelivery)) {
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
     * Одиночное событие, которое хранилище отвергает по содержимому, покидает очередь: журнал приложения
     * называет его без содержания, отчёт о доставке — по идентификатору. Иначе оно стояло бы в голове вечно.
     */
    private void quarantine(Batch batch) {
        UserActivityEvent poison = batch.events.get(0);
        String error = batch.lastError;
        log.error("user_activity_event_quarantined id={} type={} action={} error={}", poison.id(),
                poison.eventType(), poison.action(), batch.lastCode);
        lostCount.incrementAndGet();
        metrics.dropped(AuditMetrics.DELIVERY_EXHAUSTED);
        noteQuarantined(poison.id(), batch.events, error);
        releaseEvents(batch.events, false);
    }

    /**
     * Отдаёт батч адаптеру. Отказ не считается потерей, пока в буфере повтора есть место:
     * батч встаёт в очередь и повторяется с растущей паузой.
     *
     * @param firstDelivery true, пока батч не стоит в очереди повтора: отказ считается в счётчике
     *                      «не записано с первого раза» и ставит батч в очередь либо теряет его
     */
    private boolean attempt(List<UserActivityEvent> events, boolean firstDelivery) {
        return events.isEmpty() || attempt(new Batch(events), firstDelivery);
    }

    private boolean attempt(Batch batch, boolean firstDelivery) {
        List<UserActivityEvent> events = batch.events;
        if (events.isEmpty()) {
            return true;
        }
        // признак относится к этой попытке: отказ доступности после отвержения по содержимому — снова отказ
        batch.rejected = false;
        if (!firstDelivery) {
            metrics.retried(sinkName);
        }
        try {
            sink.append(events);
            if (retry.isEmpty()) {
                backoffMillis = minBackoffMillis;
            }
            releaseEvents(events, true);
            metrics.persisted(sinkName, events.size());
            return true;
        } catch (RuntimeException storeFailure) {
            metrics.sinkError(sinkName);
            // отказ по содержимому — не недоступность: хранилище ответило, компонент работоспособен
            boolean rejected = storeFailure instanceof UserActivityEventSink.RejectedBatchException;
            if (rejected) {
                batch.rejected = true;
                batch.rejections++;
            }
            batch.lastError = message(storeFailure);
            batch.lastCode = LogFailures.code(storeFailure);
            boolean lost = firstDelivery && retrySize() + events.size() > capacity;
            boolean opened = noteFailure(events, storeFailure, firstDelivery, lost);
            if (lost) {
                lostCount.addAndGet(events.size());
                // буфер повтора полон: событие теряется — сосчитанным и названным по типам, а поимённо
                // оно входит в отчёт о сбое
                log.error("user_activity_events_lost reason={} events={} by_type={}", LOSS_RETRY_BUFFER_FULL,
                        events.size(), byType(events), LogFailures.safe(storeFailure));
                releaseEvents(events, false);
                metrics.dropped(AuditMetrics.DELIVERY_EXHAUSTED, events.size());
            } else if (firstDelivery) {
                retry.addLast(batch);
            }
            if (opened) {
                log.warn("user_activity_write_failed events={} firstAction={}", events.size(),
                        events.get(0).action(), LogFailures.safe(storeFailure));
            } else if (System.nanoTime() - lastStillFailingLogNanos >= TimeUnit.MILLISECONDS.toNanos(AuditJournalDefaults.Writer.STILL_FAILING_LOG_MILLIS)) {
                lastStillFailingLogNanos = System.nanoTime();
                log.warn("user_activity_write_still_failing events={} error={}", events.size(),
                        LogFailures.code(storeFailure));
            }
            // каждая не принятая запись по недоступности — отказ хранилища как компонента
            if (!rejected) {
                notifyStoreListeners(listener -> listener.storeFailed(storeFailure));
            }
            backoffMillis = Math.min(Math.max(backoffMillis, minBackoffMillis) * 2, AuditJournalDefaults.Writer.MAX_BACKOFF_MILLIS);
            lastAttemptNanos = System.nanoTime();
            arrivalsAtLastAttempt = arrivals.get();
            touchMarker(opened);
            return false;
        }
    }

    /**
     * Батч, выбранный из буфера, возвращается в очередь повтора после ошибки уровня {@link Error}
     * (попытка ловит только {@link RuntimeException}): иначе он не записан, не в очереди и не учтён.
     * Если батч не удалось даже перевести в контракт, он потерян, сосчитан и назван по типам.
     */
    private void returnToRetry(List<UserActivityEventEntity> taken, List<UserActivityEvent> drained, Error failure) {
        int events = drained == null ? taken.size() : drained.size();
        log.error("user_activity_flush_failed events={}", events, LogFailures.safe(failure));
        if (drained == null) {
            lostWithoutContract(taken, failure);
            return;
        }
        retry.addLast(new Batch(drained));
        noteFailure(drained, new IllegalStateException("flush failed: " + failure, failure), true, false);
    }

    /**
     * Строки, из которых не собрать событие контракта, не запишет ни один повтор: потеря окончательная
     * и потому сосчитана по типам. Причина остаётся итогу серии — в журнал, не в журнал приложения.
     */
    private void lostWithoutContract(List<UserActivityEventEntity> events, Throwable cause) {
        lostCount.addAndGet(events.size());
        log.error("user_activity_events_lost reason={} events={} by_type={}", LOSS_NO_CONTRACT, events.size(),
                byTypeOf(events));
        metrics.dropped(AuditMetrics.MAPPING_FAILURE, events.size());
        releaseIds(events.stream().map(UserActivityEventEntity::getId).toList(), false);
        noteLostWithoutContract(events, cause);
    }

    private synchronized void noteLostWithoutContract(List<UserActivityEventEntity> events, Throwable cause) {
        if (episode == null) {
            episode = new FailureEpisode(Instant.now());
        }
        failedCount.addAndGet(events.size());
        episode.failedBatches++;
        episode.lost += events.size();
        for (UserActivityEventEntity event : events) {
            episode.noteLostType(event.getEventType() == null ? null : event.getEventType().name());
            if (episode.lostEvents.size() < AuditJournalDefaults.Writer.REPORT_ITEM_LIMIT) {
                episode.lostEvents.add(new LostEvent(event.getId(), null, event.getAction(), event.getUserId(),
                        event.getEntityType(), event.getEntityId(), event.getOccurredAt()));
            }
        }
        episode.lastError = "event is not convertible: " + cause;
        episode.notePending(retrySize() + buffer.size());
    }

    /**
     * Контракты событий. Строка, из которой контракт не собирается, не запишется никогда: она
     * теряется сосчитанной и названной по типам, а остальные идут в запись.
     */
    private List<UserActivityEvent> convertible(List<UserActivityEventEntity> events) {
        List<UserActivityEvent> converted = new ArrayList<>(events.size());
        List<UserActivityEventEntity> unconvertible = new ArrayList<>();
        for (UserActivityEventEntity event : events) {
            try {
                converted.add(UserActivityEventMapper.toContract(event));
            } catch (RuntimeException notAnEvent) {
                unconvertible.add(event);
            }
        }
        if (!unconvertible.isEmpty()) {
            lostWithoutContract(unconvertible, null);
        }
        return converted;
    }

    /** Потеря названа счётом и типами: поимённо её называет итог серии — событием журнала, не журналом приложения. */
    private static void logLost(List<UserActivityEvent> events, String reason) {
        log.error("user_activity_events_lost reason={} events={} by_type={}", reason, events.size(), byType(events));
    }

    /** Потерянные события по типам; тип, которого в строке нет, считается как {@code unknown}. */
    private static Map<String, Integer> byType(List<UserActivityEvent> events) {
        Map<String, Integer> byType = new TreeMap<>();
        for (UserActivityEvent event : events) {
            byType.merge(event.eventType() == null ? "unknown" : event.eventType(), 1, Integer::sum);
        }
        return byType;
    }

    /** То же для строк, из которых контракт не собирается: тип известен лишь постольку, поскольку он есть. */
    private static Map<String, Integer> byTypeOf(List<UserActivityEventEntity> events) {
        Map<String, Integer> byType = new TreeMap<>();
        for (UserActivityEventEntity event : events) {
            byType.merge(event.getEventType() == null ? "unknown" : event.getEventType().name(), 1, Integer::sum);
        }
        return byType;
    }

    /** Опустошает очередь повтора: события не принятых батчей — в порядке поступления. */
    private List<UserActivityEvent> drainRetries() {
        List<UserActivityEvent> pending = new ArrayList<>();
        Batch batch;
        while ((batch = retry.pollFirst()) != null) {
            pending.addAll(batch.events);
        }
        return pending;
    }

    private List<UserActivityEventEntity> drainBuffer() {
        List<UserActivityEventEntity> rest = new ArrayList<>();
        buffer.drainTo(rest);
        return rest;
    }

    /** Очередная порция буфера — не больше batch-max-size; пустая, когда буфер исчерпан. */
    private List<UserActivityEventEntity> takeBufferPortion() {
        List<UserActivityEventEntity> taken = new ArrayList<>(batchSize);
        buffer.drainTo(taken, batchSize);
        return taken;
    }

    /**
     * Пишет готовую порцию — тем же путём штатная работа, повторы и остановка. true — порция принята;
     * false — не принята: она стоит в очереди повтора либо потеряна.
     */
    private boolean writePortion(List<UserActivityEvent> portion) {
        try {
            return attempt(portion, true);
        } catch (Error flushFailure) {
            // порция уже выбрана из очереди: попытка ловит только RuntimeException, а без возврата
            // она оказалась бы не записана, не в очереди и не учтена
            returnToRetry(List.of(), portion, flushFailure);
            throw flushFailure;
        }
    }

    private int retrySize() {
        int size = 0;
        for (Batch batch : retry) {
            size += batch.events.size();
        }
        return size;
    }

    /**
     * Пора повторять: пауза повтора прошла — или с прошлого захода пришли новые события, и хранилище
     * могли вернуть. Новые события проверяют хранилище не чаще минимальной паузы.
     */
    private boolean retryDue() {
        long sinceAttempt = System.nanoTime() - lastAttemptNanos;
        if (sinceAttempt >= TimeUnit.MILLISECONDS.toNanos(backoffMillis)) {
            return true;
        }
        return arrivals.get() != arrivalsAtLastAttempt
                && sinceAttempt >= TimeUnit.MILLISECONDS.toNanos(minBackoffMillis);
    }

    /** Открывает сбой первым отказом; true, если это первый отказ серии. */
    private synchronized boolean noteFailure(List<UserActivityEvent> events, RuntimeException cause,
                                             boolean firstDelivery, boolean lost) {
        boolean opened = episode == null;
        if (opened) {
            episode = new FailureEpisode(firstOccurredAt(events));
        }
        if (firstDelivery) {
            failedCount.addAndGet(events.size());
            episode.failedBatches++;
            episode.noteOldest(firstOccurredAt(events));
            if (lost) {
                episode.lost += events.size();
                episode.noteLost(events);
            } else {
                episode.delayed += events.size();
            }
        }
        episode.lastError = message(cause);
        episode.notePending(retrySize() + buffer.size());
        return opened;
    }

    private static Instant firstOccurredAt(List<UserActivityEvent> events) {
        Instant first = events.isEmpty() ? null : events.get(0).occurredAt();
        return first == null ? Instant.now() : first;
    }

    /** Метка состояния узнаёт число ждущих событий: при открытии сбоя — сразу, дальше — не чаще раза в секунду. */
    private void touchMarker(boolean opened) {
        FailureEpisode current = episode;
        if (current != null) {
            marker.pending(retrySize() + buffer.size(), current.firstFailureAt, opened);
        }
    }

    private synchronized void noteDelayed(int events) {
        if (episode != null) {
            episode.delayed += events;
        }
    }

    /** Отбракованное событие — потеря: из задержанных оно переходит в потерянные и называется в отчёте. */
    private synchronized void noteQuarantined(UUID id, List<UserActivityEvent> events, String error) {
        if (episode == null) {
            episode = new FailureEpisode(firstOccurredAt(events));
        }
        if (episode.delayed > 0) {
            episode.delayed--;
        }
        episode.lost += events.size();
        episode.noteLost(events);
        if (episode.quarantined.size() < AuditJournalDefaults.Writer.REPORT_ITEM_LIMIT) {
            episode.quarantined.add(id);
        }
        episode.lastError = error;
    }

    private synchronized DeliveryReport takeEpisode() {
        FailureEpisode finished = episode;
        episode = null;
        return finished == null ? null : finished.report(REASON_RECOVERED, Instant.now(), 0, 0);
    }

    private void reportRecovered() {
        DeliveryReport report;
        synchronized (this) {
            if (episode == null || !retry.isEmpty() || !buffer.isEmpty()) {
                return;
            }
            report = takeEpisode();
        }
        marker.pending(0, null, true);
        if (report == null) {
            return;
        }
        // итог восстановления записывается тем же путём, что и события: не принятый хранилищем, он ждёт в метке
        carry(report);
        notifyDelivery(report);
        // хранилище снова принимает запись — недоступность самого журнала закончилась
        notifyStoreListeners(StoreListener::storeRecovered);
    }

    /** Доставляет итог слушателям: каждый записывает его событием через этот же писатель. */
    private void notifyDelivery(DeliveryReport report) {
        if (report == null) {
            return;
        }
        for (Consumer<DeliveryReport> listener : deliveryListeners) {
            try {
                listener.accept(report);
            } catch (RuntimeException listenerFailure) {
                log.warn("user_activity_delivery_report_failed", LogFailures.safe(listenerFailure));
            }
        }
    }

    private void notifyStoreListeners(Consumer<StoreListener> notification) {
        for (StoreListener listener : storeListeners) {
            try {
                notification.accept(listener);
            } catch (RuntimeException listenerFailure) {
                log.warn("user_activity_store_listener_failed", LogFailures.safe(listenerFailure));
            }
        }
    }

    /** Событие записано либо потеряно: задержка его доставки сосчитана, итог больше не ждёт в метке. */
    private void releaseEvents(List<UserActivityEvent> events, boolean delivered) {
        // задержка доставки — от времени события до коммита его записи: приёмник вернулся, значит строка записана
        Instant committedAt = delivered ? Instant.now() : null;
        for (UserActivityEvent event : events) {
            UUID id = event.id();
            Long enqueued = id == null ? null : enqueuedAt.remove(id);
            if (committedAt != null && enqueued != null) {
                metrics.delivered(event.occurredAt(), committedAt);
            }
            // событие итога принято хранилищем — сейчас или повтором: итог больше не ждёт в метке
            if (delivered && undeliveredReports.remove(id) != null) {
                marker.reportDelivered(id);
            }
        }
    }

    /** Событие потеряно, не попав в очередь записи: из очереди оно снимается. */
    private void releaseIds(List<UUID> ids, boolean delivered) {
        for (UUID id : ids) {
            if (id != null) {
                enqueuedAt.remove(id);
            }
            if (delivered && undeliveredReports.remove(id) != null) {
                marker.reportDelivered(id);
            }
        }
    }

    /**
     * Фаза ниже фаз веб-сервера (в Spring Boot 3.3 его запуск — {@code MAX - 2048}, graceful
     * shutdown — {@code MAX - 1024}): писатель останавливается после graceful shutdown — события
     * последних запросов уходят в очередь писателя и дописываются при остановке, а не в нитях
     * запросов. Фаза одна на оба конца, поэтому стартует он раньше приёма запросов.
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
        stoppingThread = Thread.currentThread();
        executor.shutdown();
        boolean owned = false;
        try {
            // владение очередью переходит к остановке только вместе с замком: пока нить писателя не выпустила его,
            // она может стоять внутри sink.append(), который не реагирует на прерывание
            owned = owner.tryLock(shutdownThreadWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (!owned) {
            // остановка некорректна: очередь не трогается — что ждало хранилища, знает только нить писателя.
            // Метка остаётся на диске, и следующий запуск сообщит о потерях как о неизвестных
            executor.shutdownNow();
            log.error("user_activity_writer_stop_abandoned pending={} hint=the writer thread is still inside a store write",
                    pendingCount());
            return;
        }
        try {
            // нить писателя больше ничего не пишет: задачи, оставшиеся в плановике, опускаются
            executor.shutdownNow();
            // корректная остановка не теряет очередь: дописываем то, чего нить не успела
            flushBeforeShutdown();
            // метка снимается, если всё дописано либо сохранённый итог лежит в ней
            marker.cleanStop();
        } finally {
            // остановка закончилась: пришедшее после неё в нити вызова не пишется, а теряется сосчитанным
            shutdownFinished = true;
            owner.unlock();
        }
    }

    /**
     * С повторами в пределах отведённого времени: сначала не принятые батчи, затем остаток буфера и пришедшее
     * после остановки — порциями не больше batch-max-size, тем же путём, что и штатная запись.
     */
    private void flushBeforeShutdown() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(shutdownFlushMillis);
        while (true) {
            replayRetries();
            if (retry.isEmpty()) {
                // при отказе батч уже стоит в очереди повтора либо потерян
                writeShutdownPortions();
                if (retry.isEmpty()) {
                    // всё дописано: пришедшие в это время после остановки тоже пишет остановка — последними
                    finishLate();
                    writeShutdownPortions();
                    if (retry.isEmpty()) {
                        reportRecovered();
                        return;
                    }
                    // не принятые поздние уже в очереди повтора: дальше их ждёт потеря вместе с остальным
                }
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            try {
                Thread.sleep(AuditJournalDefaults.Writer.SHUTDOWN_RETRY_PAUSE_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // очередь повтора не пуста — буфер и поздние не писались: в нити остановки их уже некому повторить
        List<UserActivityEvent> undelivered = drainRetries();
        int fromRetries = undelivered.size();
        undelivered.addAll(convertible(drainBuffer()));
        undelivered.addAll(takeLateAndFinish());
        loseUndelivered(undelivered, fromRetries);
    }

    /** Готовое к записи — порциями не больше batch-max-size, пока хранилище принимает. */
    private void writeShutdownPortions() {
        while (true) {
            List<UserActivityEvent> portion = shutdownPortion();
            if (portion.isEmpty() || !writePortion(portion)) {
                return;
            }
        }
    }

    /** Порция остановки: сначала буфер, остаток порции — пришедшие после остановки события. */
    private List<UserActivityEvent> shutdownPortion() {
        List<UserActivityEvent> portion = convertible(takeBufferPortion());
        if (portion.size() < batchSize) {
            portion.addAll(takeLate(batchSize - portion.size()));
        }
        return portion;
    }

    /** Остановка дописала всё ожидавшее: пришедшее после неё теряется, а не ждёт следующей порции. */
    private void finishLate() {
        synchronized (lateLock) {
            shutdownFinished = true;
        }
    }

    /** Остановка больше ничего не напишет: пришедшее после остановки теряется здесь, а не в нити вызова. */
    private List<UserActivityEvent> takeLateAndFinish() {
        synchronized (lateLock) {
            shutdownFinished = true;
            return drainLate();
        }
    }

    /**
     * Остановка закрыла серию сбоя: не доставленное теряется, сосчитывается и называется по типам,
     * итог серии сообщается слушателям здесь же, а не когда-нибудь позже — продолжения у серии
     * уже нет.
     *
     * @param fromRetries сколько из {@code events} уже сосчитано в отчёте серии как задержанные
     */
    private void loseUndelivered(List<UserActivityEvent> events, int fromRetries) {
        FailureEpisode finished;
        synchronized (this) {
            finished = episode;
            episode = null;
        }
        marker.pending(0, null, true);
        if (events.isEmpty()) {
            return;
        }
        lostCount.addAndGet(events.size());
        metrics.dropped(AuditMetrics.SHUTDOWN, events.size());
        log.error("user_activity_events_lost reason={} events={} earlier_lost={} by_type={}",
                LOSS_SHUTDOWN, events.size(), finished == null ? 0 : finished.lost, byType(events));
        releaseEvents(events, false);
        if (finished != null) {
            finished.noteLost(events);
            closeAsLost(finished.report(REASON_SHUTDOWN, Instant.now(), events.size(),
                    Math.min(fromRetries, events.size())));
        }
    }

    /**
     * Серия закончилась остановкой, а не восстановлением: не доставленное сосчитано потерянным,
     * задержанными остаются только те, что дописаны повтором до остановки. Итог идёт слушателям
     * тем же путём, что и события, — и хранилище может не принять и его. Тогда итог не пропадает
     * молча: он сохранён в метке состояния (его допишет следующий запуск) и назван строкой журнала
     * приложения — счётчиками, а потеря самого итога серией не становится. События, пришедшие
     * позже итога и не записанные до остановки, входят в сохранённую копию поимённо.
     */
    private void closeAsLost(DeliveryReport report) {
        if (closing) {
            // сам отчёт не принят и потерян: его потеря не открывает новую серию
            return;
        }
        closing = true;
        UUID reportId = report.eventId();
        carry(report);
        try {
            notifyDelivery(report);
        } finally {
            closing = false;
            synchronized (this) {
                episode = null;
            }
        }
        List<UserActivityEvent> parked = drainRetries();
        parked.addAll(convertible(drainBuffer()));
        // событие самого итога потеряно наравне с остальным, но в свой итог не входит
        parked.removeIf(event -> reportId.equals(event.id()));
        boolean accepted = undeliveredReports.remove(reportId) == null;
        loseLate(parked);
        if (accepted) {
            return;
        }
        // не принятый итог ждёт в метке вместе с поздними потерями
        DeliveryReport saved = parked.isEmpty() ? report : report.withLost(parked);
        carry(saved);
        // текст ошибки остаётся в итогах — в журнале и в метке: журнал приложения узнаёт только счётчики
        log.error("user_activity_delivery_report_undelivered reason={} failed_batches={} delayed_events={} lost_events={} "
                        + "lost_by_type={} buffer_size={} oldest_pending_at={}",
                saved.reason(), saved.failedBatches(), saved.delayedEvents(), saved.lostEvents(),
                saved.lostByType(), saved.bufferSize(), saved.oldestPendingAt());
    }

    /** События, не записанные до остановки после того, как итог серии составлен: потеря, сосчитанная по типам. */
    private void loseLate(List<UserActivityEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        lostCount.addAndGet(events.size());
        metrics.dropped(AuditMetrics.SHUTDOWN, events.size());
        logLost(events, LOSS_SHUTDOWN);
        releaseEvents(events, false);
    }

    private static List<UserActivityEvent> contracts(List<UserActivityEventEntity> events) {
        return events.stream().map(UserActivityEventMapper::toContract).toList();
    }

    private static String message(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    /** Батч в очереди повтора. */
    private static final class Batch {

        private final List<UserActivityEvent> events;
        /** Сколько раз хранилище отвергло батч по содержимому (накопительно), отвергнут ли он в последней попытке и её текст. */
        private int rejections;
        private boolean rejected;
        /** Текст последнего отказа — для итога серии: он уходит в журнал и в метку, не в журнал приложения. */
        private String lastError;
        /** Код последнего отказа без данных — для журнала приложения. */
        private String lastCode;

        private Batch(List<UserActivityEvent> events) {
            this.events = events;
        }
    }

    /** Серия отказов доставки: с первого отказа хранилища до восстановления либо остановки. */
    private static final class FailureEpisode {

        private final Instant firstFailureAt;
        private int failedBatches;
        private int delayed;
        private int lost;
        private String lastError;
        /** Пик очереди повтора с буфером за серию. */
        private int peakPending;
        /** Самое раннее из ждавших событий: сколько ждать пришлось дольше всего. */
        private Instant oldestPendingAt;
        /** Потерянные события серии по типам и поимённо — до предела отчёта. */
        private final Map<String, Integer> lostByType = new TreeMap<>();
        private final List<LostEvent> lostEvents = new ArrayList<>();
        /** Отбракованные события серии, поимённо — до предела отчёта. */
        private final List<UUID> quarantined = new ArrayList<>();

        private FailureEpisode(Instant firstFailureAt) {
            this.firstFailureAt = firstFailureAt;
        }

        /** Пик очереди повтора с буфером за серию. */
        private void notePending(int pending) {
            peakPending = Math.max(peakPending, pending);
        }

        private void noteOldest(Instant occurredAt) {
            if (occurredAt != null && (oldestPendingAt == null || occurredAt.isBefore(oldestPendingAt))) {
                oldestPendingAt = occurredAt;
            }
        }

        private void noteLost(List<UserActivityEvent> events) {
            for (UserActivityEvent event : events) {
                noteLostType(event.eventType());
                if (lostEvents.size() < AuditJournalDefaults.Writer.REPORT_ITEM_LIMIT) {
                    lostEvents.add(LostEvent.of(event));
                }
            }
        }

        private void noteLostType(String type) {
            lostByType.merge(type == null ? "unknown" : type, 1, Integer::sum);
        }

        /** Итог серии: недоставленное к закрытию входит в потерянные, задержанными остаются только дописанные. */
        private DeliveryReport report(String reason, Instant closedAt, int undelivered, int delayedAmongThem) {
            return new DeliveryReport(reason, firstFailureAt, closedAt, failedBatches,
                    delayed - Math.min(delayed, delayedAmongThem), lost + undelivered, false, lastError,
                    peakPending, oldestPendingAt, Map.copyOf(lostByType), List.copyOf(lostEvents),
                    List.copyOf(quarantined), null, null, 0);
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
     * Итог сбоя доставки: чем закончилась серия, сколько записей не было принято с первого раза,
     * сколько из них в итоге доставлено с задержкой и сколько потеряно — по типам и поимённо;
     * отбракованные хранилищем события входят в потерянные и называются по идентификатору.
     * Серию некорректной остановки прошлого запуска описывают {@code previousStartedAt},
     * {@code previousMarkerAt} и {@code lastKnownPending}: размер потери в ней неизвестен
     * ({@code lostEventsUnknown}).
     */
    public record DeliveryReport(
            String reason,
            Instant firstFailureAt,
            Instant closedAt,
            int failedBatches,
            int delayedEvents,
            int lostEvents,
            boolean lostEventsUnknown,
            String lastError,
            /** Пик очереди повтора с буфером за серию. */
            int bufferSize,
            Instant oldestPendingAt,
            Map<String, Integer> lostByType,
            /** Потерянные события поимённо — до предела отчёта. */
            List<LostEvent> lost,
            List<UUID> quarantinedEvents,
            Instant previousStartedAt,
            Instant previousMarkerAt,
            int lastKnownPending) {
        public DeliveryReport {
            lostByType = lostByType == null ? Map.of() : Map.copyOf(lostByType);
            lost = lost == null ? List.of() : List.copyOf(lost);
            quarantinedEvents = quarantinedEvents == null ? List.of() : List.copyOf(quarantinedEvents);
        }

        /**
         * Идентификатор события итога — из содержания итога. Тот же итог, записанный заново после
         * падения между записью события и снятием метки, получает тот же идентификатор: хранилище
         * не принимает его дважды.
         */
        public UUID eventId() {
            String identity = reason + "|" + closedAt + "|" + firstFailureAt + "|" + failedBatches + "|"
                    + delayedEvents + "|" + lostEvents + "|" + lostEventsUnknown + "|" + bufferSize + "|"
                    + oldestPendingAt + "|" + lastKnownPending + "|" + previousStartedAt + "|"
                    + new TreeMap<>(lostByType) + "|" + quarantinedEvents + "|" + lost;
            return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        }

        /** Тот же итог с потерями, пришедшими после его составления: по счётчикам, по типам и поимённо. */
        DeliveryReport withLost(List<UserActivityEvent> late) {
            Map<String, Integer> byType = new TreeMap<>(lostByType);
            List<LostEvent> named = new ArrayList<>(lost);
            for (UserActivityEvent event : late) {
                byType.merge(event.eventType() == null ? "unknown" : event.eventType(), 1, Integer::sum);
                if (named.size() < AuditJournalDefaults.Writer.REPORT_ITEM_LIMIT) {
                    named.add(LostEvent.of(event));
                }
            }
            return new DeliveryReport(reason, firstFailureAt, closedAt, failedBatches, delayedEvents,
                    lostEvents + late.size(), lostEventsUnknown, lastError, bufferSize, oldestPendingAt, byType, named,
                    quarantinedEvents, previousStartedAt, previousMarkerAt, lastKnownPending);
        }
    }

    /** Идентичность события: по нему итог серии — событие журнала, не журнал приложения — называет потерю. */
    public record LostEvent(UUID id, String type, String action, String userId, String entityType, String entityId,
                            Instant occurredAt) {
        static LostEvent of(UserActivityEvent event) {
            return new LostEvent(event.id(), event.eventType(), event.action(), event.userId(), event.entityType(),
                    event.entityId(), event.occurredAt());
        }
    }
}

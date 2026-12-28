package ru.hgd.sdlc.adapters.http.auth;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Сливает повторы событий аутентификации одного ключа — запросы по одному API-ключу с одного адреса,
 * один и тот же отклонённый токен, анонимные запросы к тому же маршруту — в окне. Событие, открывшее
 * окно, пишется сразу; повторы внутри окна только считаются и не теряются: закрывшееся окно пишет ещё
 * одно событие — с числом повторов и временем первого и последнего из них, — а запрос, пришедший после
 * окна раньше того, делает это сам. Так журнал не заливается опросами и подбором, а сумма событий
 * окна сходится с числом запросов.
 * <p>
 * Окна живут в памяти экземпляра: на нескольких экземплярах у каждого свои окна и свои строки.
 * Число отслеживаемых ключей ограничено: новому ключу сверх предела — окно переполнения, так что число
 * строк за окно и число живых окон остаются ограниченными и при переборе ключей или адресов.
 * Проверка закрывшихся окон идёт и по таймеру: последний поток повторов записывается и тогда, когда
 * новых запросов за этим ключом больше нет.
 */
public final class AuthEventCoalescer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AuthEventCoalescer.class);

    /** Ключ окна переполнения: события, которым не хватило числа разных ключей. */
    static final String OVERFLOW_PREFIX = "overflow|";
    /** Событие объединяет разные ключи, которым не хватило предела: их число — в сведениях окна. */
    static final String OVERFLOW = "overflow";
    static final String REQUESTS_IN_WINDOW = "requests_in_window";
    static final String FIRST_REQUEST_AT = "first_request_at";
    static final String LAST_REQUEST_AT = "last_request_at";
    /** Событие стоит за повторами: запросы, которые оно объединяет, не были записаны сразу. */
    static final String REPEATS = "repeats";
    /**
     * Фаза сразу после веб-сервера и раньше писателя журнала: при остановке новых запросов уже нет,
     * а очередь писателя ещё принимает не записанные повторы.
     */
    private static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 3_072;

    final int windowSeconds;
    private final Clock clock;
    /** Куда уходят события; null — журнал в этом контексте не ведётся, ключи не запоминаются. */
    private final Consumer<UserActivityRecord> sink;
    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();
    private final long sweepNanos;
    private final AtomicLong lastSweepNanos = new AtomicLong();
    /** Сколько открытых окон принадлежит отклонённым учётным данным (без окон переполнения). */
    private final AtomicInteger rejectionKeys = new AtomicInteger();
    /** Сколько открытых окон — переполнение: они не занимают места в числе ключей прочих событий. */
    private final AtomicInteger overflowWindows = new AtomicInteger();
    /** Открытые окна отказов с названной учётной записью или ключом. */
    private final AtomicInteger identifiedKeys = new AtomicInteger();
    /** Открытые анонимные окна по корзинам адреса. */
    private final AtomicIntegerArray anonymousKeys = new AtomicIntegerArray(AuditJournalDefaults.Coalescing.OVERFLOW_ADDRESS_BUCKETS);
    private volatile boolean running;
    private ScheduledExecutorService executor;

    /** Без журнала: события не пишутся и ключи не запоминаются. */
    public AuthEventCoalescer(int windowSeconds) {
        this(windowSeconds, Clock.systemUTC(), null);
    }

    public AuthEventCoalescer(int windowSeconds, Consumer<UserActivityRecord> sink) {
        this(windowSeconds, Clock.systemUTC(), sink);
    }

    AuthEventCoalescer(int windowSeconds, Clock clock, Consumer<UserActivityRecord> sink) {
        this.windowSeconds = Math.max(1, windowSeconds);
        this.clock = clock;
        this.sink = sink;
        this.sweepNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1_000L, this.windowSeconds * 1_000L / AuditJournalDefaults.Coalescing.SWEEP_SHARE));
    }

    /** Ведёт ли этот экземпляр журнал: без него события не пишутся вовсе. */
    public boolean isEnabled() {
        return sink != null;
    }

    /**
     * Регистрирует событие. Записывается сразу, если окно ключа было закрыто или его ещё не было;
     * иначе событие — повтор и только считается.
     */
    public void offer(String key, UserActivityRecord record) {
        if (sink == null) {
            return;
        }
        Instant now = clock.instant();
        sweepIfDue(now);
        // новому ключу сверх предела — окно переполнения: число строк за окно остаётся ограниченным
        String target = overflowKey(key, record);
        boolean overflow = !key.startsWith(OVERFLOW_PREFIX) && !target.equals(key);
        String bucketKey = overflow ? target : key;
        boolean rejection = isRejection(record) && !overflow;
        int group = !rejection ? NOT_COUNTED
                : isIdentified(record) ? IDENTIFIED : anonymousBucket(addressOf(record)) + FIRST_ANONYMOUS_BUCKET;
        List<UserActivityRecord> emitted = new ArrayList<>(2);
        List<Integer> releaseCounters = new ArrayList<>(1);
        windows.compute(bucketKey, (ignored, window) -> {
            if (window != null && isOpen(window, now)) {
                window.merged++;
                if (window.firstMergedAt == null) {
                    window.firstMergedAt = now;
                }
                window.lastMergedAt = now;
                return window;
            }
            // окно закрылось, а проверка ещё не пришла: не записанные повторы уходят вместе с новым событием
            if (window != null) {
                if (window.merged > 0) {
                    emitted.add(trailing(window));
                }
                release(window);
            }
            releaseCounters.add(group);
            if (overflow) {
                overflowWindows.incrementAndGet();
            }
            emitted.add(leading(overflow ? asOverflow(record) : record, now));
            return new Window(now, record, group, overflow);
        });
        emit(emitted);
        releaseCounters.forEach(this::count);
    }

    /**
     * Новому ключу сверх предела — окно переполнения по виду события, причине и корзине адреса; иначе тот же ключ.
     * Адрес свёрнут в корзины: клиент, меняющий адреса, не плодит окна, а их число ограничено видами и причинами.
     * Имя действия в ключ не входит: его выбирает клиент (метод запроса), и число окон остаётся
     * ограниченным и при переборе действий; самих окон переполнения тоже не больше предела.
     */
    private String overflowKey(String key, UserActivityRecord record) {
        if (windows.containsKey(key) || key.startsWith(OVERFLOW_PREFIX)) {
            return key;
        }
        boolean rejection = isRejection(record);
        boolean room;
        if (!rejection) {
            room = windows.size() - overflowWindows.get() < AuditJournalDefaults.Coalescing.MAX_TRACKED_KEYS;
        } else if (isIdentified(record)) {
            room = rejectionKeys.get() < AuditJournalDefaults.Coalescing.MAX_REJECTION_KEYS && identifiedKeys.get() < AuditJournalDefaults.Coalescing.MAX_IDENTIFIED_REJECTION_KEYS;
        } else {
            // анонимный отказ занимает и общий бюджет, и долю своей корзины адресов
            room = rejectionKeys.get() < AuditJournalDefaults.Coalescing.MAX_REJECTION_KEYS
                    && anonymousKeys.get(anonymousBucket(addressOf(record))) < AuditJournalDefaults.Coalescing.MAX_ANONYMOUS_KEYS_PER_BUCKET;
        }
        if (room) {
            return key;
        }
        int bucket = anonymousBucket(addressOf(record));
        String overflow = OVERFLOW_PREFIX + record.getType() + '|' + record.getErrorCode() + '|' + bucket;
        if (windows.containsKey(overflow) || overflowWindows.get() < AuditJournalDefaults.Coalescing.MAX_OVERFLOW_WINDOWS) {
            return overflow;
        }
        // последнее помещение: одно окно на корзину адреса, что бы ни было в событии
        return OVERFLOW_PREFIX + "*|" + bucket;
    }

    /**
     * Отказ называет учётную запись или ключ: его событие — не анонимный мусор, у него своя доля бюджета.
     * Пустое имя — не имя: журнал хранит его как «anonymous», и бюджет у события анонимный.
     */
    static boolean isIdentified(UserActivityRecord record) {
        if (record.getNamesAccount() != null) {
            return record.getNamesAccount();
        }
        return record.getUserId() != null && !record.getUserId().isBlank()
                && !UserActivityRecord.ANONYMOUS.equals(record.getUserId());
    }

    private static String addressOf(UserActivityRecord record) {
        return record.getContext() == null || record.getContext().ip() == null ? "" : record.getContext().ip();
    }

    private static int anonymousBucket(String address) {
        int bucket = address.hashCode() % AuditJournalDefaults.Coalescing.OVERFLOW_ADDRESS_BUCKETS;
        return bucket < 0 ? bucket + AuditJournalDefaults.Coalescing.OVERFLOW_ADDRESS_BUCKETS : bucket;
    }

    /** Группа окна в счётчиках бюджета: не считается, отказ с известной учётной записью, корзина анонимных. */
    private static final int NOT_COUNTED = -1;
    private static final int IDENTIFIED = 0;
    private static final int FIRST_ANONYMOUS_BUCKET = 1;

    private void count(int group) {
        if (group == IDENTIFIED) {
            identifiedKeys.incrementAndGet();
            rejectionKeys.incrementAndGet();
        } else if (group >= FIRST_ANONYMOUS_BUCKET) {
            anonymousKeys.incrementAndGet(group - FIRST_ANONYMOUS_BUCKET);
            rejectionKeys.incrementAndGet();
        }
    }

    private void release(Window window) {
        if (window.group == IDENTIFIED) {
            identifiedKeys.decrementAndGet();
            rejectionKeys.decrementAndGet();
        } else if (window.group >= FIRST_ANONYMOUS_BUCKET) {
            anonymousKeys.decrementAndGet(window.group - FIRST_ANONYMOUS_BUCKET);
            rejectionKeys.decrementAndGet();
        }
        if (window.overflow) {
            overflowWindows.decrementAndGet();
        }
    }

    /** Отклонённые учётные данные или отказ в доступе: событие, которое аноним может плодить сам. */
    private static boolean isRejection(UserActivityRecord record) {
        return record.getResult() != null && record.getResult() != ActivityResult.SUCCESS;
    }

    private static UserActivityRecord asOverflow(UserActivityRecord record) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (record.getDetails() != null) {
            details.putAll(record.getDetails());
        }
        details.put(OVERFLOW, true);
        return record.toBuilder().details(details).build();
    }

    /** Записывает повторы всех закрывшихся окон — и только их: открытое окно ещё может накопить повторы. */
    public void sweep() {
        emit(closed(clock.instant()));
    }

    /** Записывает повторы всех окон, открытых тоже: при остановке экземпляра нового уже не будет. */
    public void flush() {
        emit(closed(null));
    }

    /** Забывает все окна, ничего не дописывая: окно живёт в памяти экземпляра, и в тестах одного контекста
     *  повтор из предыдущего теста иначе сливался бы с первым событием следующего. */
    public synchronized void discard() {
        windows.clear();
        rejectionKeys.set(0);
        identifiedKeys.set(0);
        overflowWindows.set(0);
        for (int i = 0; i < anonymousKeys.length(); i++) {
            anonymousKeys.set(i, 0);
        }
    }

    /** Сколько ключей отслеживается сейчас. */
    public int trackedKeys() {
        return windows.size();
    }

    private boolean isOpen(Window window, Instant now) {
        return window.startedAt.plusSeconds(windowSeconds).isAfter(now);
    }

    /** Повторная проверка — не чаще раза в такт; такт короче окна, и окно закрывается не позже такта. */
    private void sweepIfDue(Instant now) {
        long current = System.nanoTime();
        long last = lastSweepNanos.get();
        if (current - last < sweepNanos || !lastSweepNanos.compareAndSet(last, current)) {
            return;
        }
        emit(closed(now));
    }

    /** Повторы закрывшихся окон; {@code now == null} — всех окон. */
    private List<UserActivityRecord> closed(Instant now) {
        List<UserActivityRecord> trailing = new ArrayList<>();
        for (Map.Entry<String, Window> entry : windows.entrySet()) {
            windows.computeIfPresent(entry.getKey(), (key, window) -> {
                if (now != null && isOpen(window, now)) {
                    return window;
                }
                if (window.merged > 0) {
                    trailing.add(trailing(window));
                }
                release(window);
                return null;
            });
        }
        return trailing;
    }

    private static UserActivityRecord leading(UserActivityRecord record, Instant now) {
        return record.toBuilder().coalesceCount(1)
                .details(withWindow(record.getDetails(), 1, now, now, false))
                .build();
    }

    private static UserActivityRecord trailing(Window window) {
        return window.first.toBuilder().coalesceCount(window.merged)
                .details(withWindow(window.first.getDetails(), window.merged, window.firstMergedAt,
                        window.lastMergedAt, true))
                .build();
    }

    /** Сведения об окне — в деталях события, после деталей точки захвата. */
    private static Map<String, Object> withWindow(Map<String, Object> details, int requests, Instant first,
                                                  Instant last, boolean repeats) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (details != null) {
            copy.putAll(details);
        }
        copy.put(REQUESTS_IN_WINDOW, requests);
        copy.put(FIRST_REQUEST_AT, first.toString());
        copy.put(LAST_REQUEST_AT, last.toString());
        if (repeats) {
            copy.put(REPEATS, true);
        }
        return copy;
    }

    private void emit(List<UserActivityRecord> records) {
        for (UserActivityRecord record : records) {
            try {
                sink.accept(record);
            } catch (RuntimeException journalFailure) {
                // журнал не должен мешать аутентификации
                log.warn("user_activity_auth_event_failed type={} action={} error={}", record.getType(),
                        record.getAction(), journalFailure.toString());
            }
        }
    }

    @Override
    public void start() {
        if (!isEnabled()) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "user-activity-auth-coalescer");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::sweepQuietly, sweepNanos, sweepNanos, TimeUnit.NANOSECONDS);
        running = true;
    }

    private void sweepQuietly() {
        try {
            sweep();
        } catch (RuntimeException failure) {
            log.warn("user_activity_auth_sweep_failed error={}", failure.toString());
        }
    }

    @Override
    public void stop() {
        running = false;
        if (executor != null) {
            executor.shutdownNow();
        }
        // не записанные повторы уходят в очередь писателя, пока тот ещё работает
        flush();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return isEnabled();
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Window {

        private final Instant startedAt;
        /** Событие, открывшее окно: повторы пишутся на его основе — тем же адресом, агентом и маршрутом. */
        private final UserActivityRecord first;
        /** Группа окна в счётчиках бюджета отказов: {@link #NOT_COUNTED}, {@link #IDENTIFIED} или корзина анонимных. */
        private final int group;
        /** Окно переполнения: место в числе ключей прочих событий не занимает. */
        private final boolean overflow;
        private int merged;
        private Instant firstMergedAt;
        private Instant lastMergedAt;
    }
}

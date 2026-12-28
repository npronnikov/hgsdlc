package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Окна повторов одного события без содержимого различия: неудачный вход с неизвестным логином
 * или с непрошедшим проверку телом с одного адреса. Первое событие окна пишется сразу, повторы
 * считаются и дописываются одним событием с их числом, когда окно закрылось. Так поток таких
 * запросов — анонимный и дешёвый для отправителя — не превращается в поток строк, а сумма
 * событий окна сходится с числом запросов. Число окон ограниченно, и одному адресу принадлежит
 * только его доля: новому ключу сверх предела не находится окна, событие теряется сосчитанным,
 * и о переполнении пишет строка журнала приложения. Прежде чем отказать, освобождаются
 * закрывшиеся окна.
 */
public final class RejectionWindows {

    private static final Logger log = LoggerFactory.getLogger(RejectionWindows.class);

    static final int MAX_KEYS = 2_000;
    /** Доля окон на один адрес: клиент, перебирающий логины, не занимает весь бюджет и не лишает журнала остальных. */
    static final int MAX_KEYS_PER_ADDRESS = 200;

    private final int windowSeconds;
    private final Supplier<Instant> clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    /** Открытые окна по адресу. */
    private final ConcurrentHashMap<String, AtomicInteger> perAddress = new ConcurrentHashMap<>();
    private final AtomicLong overflow = new AtomicLong();
    private final AtomicLong lastOverflowLogNanos = new AtomicLong();
    private final AtomicLong lastSweepNanos = new AtomicLong();

    public RejectionWindows(int windowSeconds) {
        this(windowSeconds, Instant::now);
    }

    RejectionWindows(int windowSeconds, Supplier<Instant> clock) {
        this.windowSeconds = windowSeconds;
        this.clock = clock;
    }

    /**
     * Пропускает событие через окно ключа. Первое событие окна пишется сразу; повтор только считается,
     * а закрывшееся окно дописывает повторы событием с числом их и временем первого и последнего.
     * Сверх предела окон — общего или доли адреса — событие не пишется и сосчитается потерянным.
     */
    public void offer(String key, String address, UserActivityRecord record, Consumer<UserActivityRecord> sink) {
        Instant now = clock.get();
        // повторы закрывшихся окон других ключей дописываются с новым отказом, не только по таймеру
        long current = System.nanoTime();
        long lastSweep = lastSweepNanos.get();
        if (current - lastSweep >= TimeUnit.SECONDS.toNanos(windowSeconds) && lastSweepNanos.compareAndSet(lastSweep, current)) {
            evictClosed(now).forEach(sink);
        }
        if (!windows.containsKey(key) && !hasRoom(address, now, sink)) {
            noteOverflow();
            return;
        }
        List<UserActivityRecord> before = new ArrayList<>(1);
        boolean[] leading = new boolean[1];
        windows.compute(key, (ignored, window) -> {
            if (window != null && window.startedAt.plusSeconds(windowSeconds).isAfter(now)) {
                window.repeats++;
                window.lastAt = now;
                return window;
            }
            if (window == null) {
                perAddress.computeIfAbsent(address, ignoredAddress -> new AtomicInteger()).incrementAndGet();
            } else {
                release(window.address);
                // окно закрылось, а проверка ещё не пришла: не записанные повторы уходят до нового первого события
                if (window.repeats > 0) {
                    before.add(trailing(window));
                }
            }
            leading[0] = true;
            return new Window(now, record, address);
        });
        before.forEach(sink);
        if (leading[0]) {
            sink.accept(record);
        }
    }

    /** Событие, у которого адреса нет: все они считаются одним адресом. */
    public void offer(String key, UserActivityRecord record, Consumer<UserActivityRecord> sink) {
        offer(key, "", record, sink);
    }

    /** Есть ли место новому окну адреса; места закрывшихся окон освобождаются тут же, их повторы дописываются. */
    private boolean hasRoom(String address, Instant now, Consumer<UserActivityRecord> sink) {
        AtomicInteger opened = perAddress.get(address);
        if (opened != null && opened.get() >= MAX_KEYS_PER_ADDRESS) {
            return false;
        }
        if (windows.size() >= MAX_KEYS) {
            evictClosed(now).forEach(sink);
        }
        return windows.size() < MAX_KEYS;
    }

    /** Забывает все окна, ничего не дописывая — окна живут в памяти экземпляра, и в тестах одного контекста повтор из предыдущего теста иначе сливался бы с первым событием следующего. */
    public void discard() {
        windows.clear();
        perAddress.clear();
        overflow.set(0);
    }

    /** Сколько окон открыто сейчас. */
    public int openWindows() {
        return windows.size();
    }

    /** Число событий, не получивших окна из-за предела: их журнал не видит по отдельности. */
    public long overflowed() {
        return overflow.get();
    }

    /** Дописывает повторы всех закрытых окон (вызов по таймеру и с новым событием). */
    public void flush(Consumer<UserActivityRecord> sink) {
        evictClosed(clock.get()).forEach(sink);
    }

    /** Дописывает повторы всех окон, открытых тоже (остановка экземпляра): нового события уже не будет. */
    public void flushAll(Consumer<UserActivityRecord> sink) {
        evictClosed(null).forEach(sink);
    }

    /**
     * Убирает закрывшиеся окна и возвращает их не записанные повторы. Убирает через {@code computeIfPresent}:
     * повтор, пришедший в окно между проверкой и удалением, не дописывает эти повторы второй раз.
     */
    private List<UserActivityRecord> evictClosed(Instant now) {
        List<UserActivityRecord> trailing = new ArrayList<>();
        for (String key : windows.keySet()) {
            windows.computeIfPresent(key, (ignored, window) -> {
                if (now != null && window.startedAt.plusSeconds(windowSeconds).isAfter(now)) {
                    return window;
                }
                release(window.address);
                if (window.repeats > 0) {
                    trailing.add(trailing(window));
                }
                return null;
            });
        }
        return trailing;
    }

    private void release(String address) {
        perAddress.computeIfPresent(address, (ignored, opened) -> opened.decrementAndGet() > 0 ? opened : null);
    }

    /** Переполнение видно в журнале приложения — не чаще раза за окно. */
    private void noteOverflow() {
        long dropped = overflow.incrementAndGet();
        long now = System.nanoTime();
        long last = lastOverflowLogNanos.get();
        if (now - last >= TimeUnit.SECONDS.toNanos(windowSeconds) && lastOverflowLogNanos.compareAndSet(last, now)) {
            log.warn("user_activity_rejection_windows_overflowed dropped_total={} open_windows={}", dropped, windows.size());
        }
    }

    private static UserActivityRecord trailing(Window window) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (window.first.getDetails() != null) {
            details.putAll(window.first.getDetails());
        }
        details.put("repeats", true);
        details.put("requests_in_window", window.repeats);
        details.put("first_request_at", window.startedAt.toString());
        details.put("last_request_at", window.lastAt.toString());
        return window.first.toBuilder().coalesceCount(window.repeats).details(details).build();
    }

    private static final class Window {
        private final Instant startedAt;
        private final UserActivityRecord first;
        /** Адрес, на счёт которого открыто окно. */
        private final String address;
        private int repeats;
        private Instant lastAt;

        private Window(Instant startedAt, UserActivityRecord first, String address) {
            this.startedAt = startedAt;
            this.lastAt = startedAt;
            this.first = first;
            this.address = address;
        }
    }
}

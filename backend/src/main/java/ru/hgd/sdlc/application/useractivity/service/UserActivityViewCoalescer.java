package ru.hgd.sdlc.application.useractivity.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Сливает повторы одного и того же просмотра. Пока идёт окно, повторные просмотры того же
 * пользователя, ресурса и действия не пишутся, а считаются; первое событие после окна
 * сообщает, сколько просмотров оно объединяет. Консоль запуска опрашивает детальный запрос
 * каждые две секунды — без слияния просмотры забили бы журнал опросами.
 */
@Component
public class UserActivityViewCoalescer {

    private static final int MAX_TRACKED_KEYS = 10_000;

    private final int windowSeconds;
    private final Clock clock;
    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    @Autowired
    public UserActivityViewCoalescer(AuditUserActivityProperties properties) {
        this(properties.getViewCoalesceSeconds(), Clock.systemUTC());
    }

    UserActivityViewCoalescer(int windowSeconds, Clock clock) {
        this.windowSeconds = Math.max(1, windowSeconds);
        this.clock = clock;
    }

    /**
     * Регистрирует просмотр. Возвращает, сколько просмотров объединяет событие, которое надо
     * записать, либо 0, если просмотр слит с уже записанным.
     */
    public int offer(String key) {
        Instant now = clock.instant();
        prune(now);
        AtomicInteger result = new AtomicInteger();
        windows.compute(key, (ignored, window) -> {
            if (window != null && window.startedAt.plusSeconds(windowSeconds).isAfter(now)) {
                window.merged.incrementAndGet();
                result.set(0);
                return window;
            }
            result.set((window == null ? 0 : window.merged.get()) + 1);
            return new Window(now);
        });
        return result.get();
    }

    /** Окна давно не спрашивавших ключей не должны копиться: чистим, когда ключей стало много. */
    private void prune(Instant now) {
        if (windows.size() <= MAX_TRACKED_KEYS) {
            return;
        }
        windows.keySet().removeIf(key -> {
            Window window = windows.get(key);
            return window == null || !window.startedAt.plusSeconds(windowSeconds).isAfter(now);
        });
    }

    private static final class Window {
        private final Instant startedAt;
        private final AtomicInteger merged = new AtomicInteger();

        private Window(Instant startedAt) {
            this.startedAt = startedAt;
        }
    }
}

package ru.hgd.sdlc.application.useractivity.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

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
 * <p>
 * Окно открывается только для просмотра, который будет записан: окно от просмотра
 * выключенной категории поглотило бы первое открытие после включения.
 */
@Component
public class UserActivityViewCoalescer {

    private static final int MAX_TRACKED_KEYS = 10_000;

    private final int windowSeconds;
    private final Clock clock;
    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    // Внедрение полем: коалесцер собирается вручную в тестах без контекста
    @Autowired(required = false)
    private UserActivitySettingsCache settings;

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
        return offer(key, null);
    }

    /**
     * Регистрирует просмотр списка, у которого известно, сколько записей показано ({@code shown};
     * null — не список). Повтор с тем же или меньшим числом записей сливается с уже записанным;
     * показано больше — пользователь дозагрузил список, и это отдельное событие с новым составом.
     */
    public int offer(String key, Integer shown) {
        if (settings != null && !settings.isEnabled(ActivityCategory.USER_VIEW)) {
            return 0;
        }
        Instant now = clock.instant();
        prune(now);
        AtomicInteger result = new AtomicInteger();
        windows.compute(key, (ignored, window) -> {
            if (window != null && window.startedAt.plusSeconds(windowSeconds).isAfter(now)) {
                if (shown == null || window.shown == null || shown <= window.shown) {
                    window.merged.incrementAndGet();
                    result.set(0);
                    return window;
                }
                window.shown = shown;
                result.set(1);
                return window;
            }
            result.set((window == null ? 0 : window.merged.get()) + 1);
            return new Window(now, shown);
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
        /** Сколько записей списка показано событием, открывшим окно; null — не список. */
        private volatile Integer shown;

        private Window(Instant startedAt, Integer shown) {
            this.startedAt = startedAt;
            this.shown = shown;
        }
    }
}

package ru.hgd.sdlc.application.useractivity.service;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

/**
 * Кэш флагов включения и сроков хранения: TTL 30 секунд и мгновенный сброс
 * при изменении настроек — переключение применяется без перезапуска.
 */
@Component
public class UserActivitySettingsCache {

    private static final long TTL_NANOS = Duration.ofSeconds(30).toNanos();

    private final UserActivitySettingsResolver resolver;

    private volatile Map<ActivityCategory, CategorySettings> cached;
    private volatile long expiresAtNanos;

    public UserActivitySettingsCache(UserActivitySettingsResolver resolver) {
        this.resolver = resolver;
    }

    public CategorySettings get(ActivityCategory category) {
        Map<ActivityCategory, CategorySettings> snapshot = cached;
        if (snapshot == null || System.nanoTime() - expiresAtNanos >= 0) {
            Map<ActivityCategory, CategorySettings> fresh = new EnumMap<>(ActivityCategory.class);
            for (CategorySettings settings : resolver.all()) {
                fresh.put(settings.category(), settings);
            }
            cached = snapshot = Map.copyOf(fresh);
            expiresAtNanos = System.nanoTime() + TTL_NANOS;
        }
        return snapshot.get(category);
    }

    public boolean isEnabled(ActivityCategory category) {
        return get(category).enabled();
    }

    public int retentionDays(ActivityCategory category) {
        return get(category).retentionDays();
    }

    @EventListener
    public void onSettingsChanged(UserActivitySettingsChangedEvent event) {
        cached = null;
    }
}

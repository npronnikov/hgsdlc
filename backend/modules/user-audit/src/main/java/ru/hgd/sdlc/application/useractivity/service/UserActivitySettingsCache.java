package ru.hgd.sdlc.application.useractivity.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Кэш флагов включения и сроков хранения: TTL 30 секунд и мгновенный сброс
 * при изменении настроек — переключение применяется без перезапуска.
 * <p>
 * Значение, которое читалось из базы, пока настройки менялись, в кэше не остаётся: номер поколения
 * меняется при каждом сбросе, и чтение, начатое до него, сделается заново — иначе параллельный
 * читатель подменил бы сброс старым значением на целый срок.
 */
@Component
@RequiredArgsConstructor
public class UserActivitySettingsCache {

    private final UserActivitySettingsResolver resolver;

    private volatile Map<ActivityCategory, CategorySettings> cached;
    private volatile long expiresAtNanos;
    /** Поколение, в котором наполнен кэш. */
    private volatile long cachedGeneration;
    private final AtomicLong generation = new AtomicLong();

    public CategorySettings get(ActivityCategory category) {
        for (int attempt = 0; ; attempt++) {
            long seen = generation.get();
            Map<ActivityCategory, CategorySettings> snapshot = cached;
            if (snapshot == null || System.nanoTime() - expiresAtNanos >= 0 || cachedGeneration != seen) {
                Map<ActivityCategory, CategorySettings> fresh = new EnumMap<>(ActivityCategory.class);
                for (CategorySettings settings : resolver.all()) {
                    fresh.put(settings.category(), settings);
                }
                if (generation.get() != seen && attempt < AuditJournalDefaults.Settings.REFILL_ATTEMPTS) {
                    // настройки изменились, пока их читали: прочитанное могло устареть до коммита
                    continue;
                }
                cached = snapshot = Map.copyOf(fresh);
                cachedGeneration = generation.get();
                expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(AuditJournalDefaults.Settings.CACHE_TTL_MILLIS);
            }
            return snapshot.get(category);
        }
    }

    public boolean isEnabled(ActivityCategory category) {
        return get(category).enabled();
    }

    public int retentionDays(ActivityCategory category) {
        return get(category).retentionDays();
    }

    /**
     * Действующие настройки всех категорий прямо из базы, одним запросом — мимо кеша. Для работы
     * с необратимыми действиями: в кеше этого экземпляра срок хранения мог остаться прежним после
     * того, как его увеличили на другом.
     */
    public Map<ActivityCategory, CategorySettings> current() {
        return resolver.current();
    }

    @EventListener
    public void onSettingsChanged(UserActivitySettingsChangedEvent event) {
        generation.incrementAndGet();
        cached = null;
    }
}

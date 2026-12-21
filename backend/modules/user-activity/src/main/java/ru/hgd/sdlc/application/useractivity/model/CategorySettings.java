package ru.hgd.sdlc.application.useractivity.model;

import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

/**
 * Действующие настройки типа: включение и срок хранения в днях.
 * {@code *Overridden} — значение взято из system_settings, а не из YAML.
 * {@code captureAvailable} — запись событий этого типа реализована; пока нет, тип
 * всегда выключен и остаётся только указать, что он появится позже.
 */
public record CategorySettings(
        ActivityCategory category,
        boolean enabled,
        int retentionDays,
        boolean enabledOverridden,
        boolean retentionOverridden,
        boolean defaultEnabled,
        int defaultRetentionDays,
        boolean captureAvailable,
        /** Категория обязательна: её нельзя выключить и ей нельзя менять срок. */
        boolean mandatory
) {
    public CategorySettings(ActivityCategory category, boolean enabled, int retentionDays, boolean enabledOverridden,
                           boolean retentionOverridden, boolean defaultEnabled, int defaultRetentionDays,
                           boolean captureAvailable) {
        this(category, enabled, retentionDays, enabledOverridden, retentionOverridden, defaultEnabled,
                defaultRetentionDays, captureAvailable, false);
    }
}

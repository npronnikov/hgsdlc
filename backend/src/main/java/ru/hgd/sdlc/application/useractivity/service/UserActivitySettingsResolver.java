package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.util.Arrays;
import java.util.List;

/**
 * Действующие настройки типа по схеме «значение из БД или дефолт из YAML».
 * Без кэша: горячий путь идёт через {@link UserActivitySettingsCache}.
 */
@Component
public class UserActivitySettingsResolver {

    static final String KEY_PREFIX = "audit.user_activity.events.";
    static final int MIN_RETENTION_DAYS = 1;
    static final int MAX_RETENTION_DAYS = 3650;

    private static final Logger log = LoggerFactory.getLogger(UserActivitySettingsResolver.class);

    private final AuditUserActivityProperties properties;
    private final SystemSettingStore settingStore;

    public UserActivitySettingsResolver(AuditUserActivityProperties properties, SystemSettingStore settingStore) {
        this.properties = properties;
        this.settingStore = settingStore;
    }

    public static String enabledKey(ActivityCategory category) {
        return KEY_PREFIX + category.key() + ".enabled";
    }

    public static String retentionKey(ActivityCategory category) {
        return KEY_PREFIX + category.key() + ".retention_days";
    }

    public CategorySettings resolve(ActivityCategory category) {
        AuditUserActivityProperties.CategoryDefaults defaults = properties.defaultsFor(category);
        boolean captureAvailable = category.captureImplemented();
        Boolean enabledOverride = captureAvailable ? readBoolean(enabledKey(category)) : null;
        Integer retentionOverride = readInt(retentionKey(category), MIN_RETENTION_DAYS, MAX_RETENTION_DAYS);
        // политика действует и на то, что уже хранится: выключенное или переопределённое до того,
        // как категория стала обязательной, значение не выключает её и не меняет срок
        if (properties.isMandatory(category)) {
            if (Boolean.FALSE.equals(enabledOverride)) {
                log.warn("user_activity_setting_ignored key={} reason=mandatory_category", enabledKey(category));
                enabledOverride = null;
            }
            if (retentionOverride != null) {
                log.warn("user_activity_setting_ignored key={} reason=mandatory_category", retentionKey(category));
                retentionOverride = null;
            }
        }
        int retention = retentionOverride != null ? retentionOverride : defaults.getRetentionDays();
        return new CategorySettings(
                category,
                captureAvailable && (enabledOverride != null ? enabledOverride : defaults.isEnabled()),
                // срок короче заданной границы не действует, откуда бы он ни пришёл
                properties.retentionFloorDays(retention),
                enabledOverride != null,
                retentionOverride != null,
                defaults.isEnabled(),
                properties.retentionFloorDays(defaults.getRetentionDays()),
                captureAvailable,
                properties.isMandatory(category)
        );
    }

    public List<CategorySettings> all() {
        return Arrays.stream(ActivityCategory.values()).map(this::resolve).toList();
    }

    private Boolean readBoolean(String key) {
        return settingStore.findSetting(key).map(SystemSetting::getSettingValue)
                .map(String::trim).filter(value -> !value.isEmpty())
                .map(value -> {
                    if (value.equalsIgnoreCase("true")) {
                        return Boolean.TRUE;
                    }
                    if (value.equalsIgnoreCase("false")) {
                        return Boolean.FALSE;
                    }
                    log.warn("user_activity_setting_invalid key={} value={}", key, value);
                    return null;
                })
                .orElse(null);
    }

    private Integer readInt(String key, int min, int max) {
        return settingStore.findSetting(key).map(SystemSetting::getSettingValue)
                .map(String::trim).filter(value -> !value.isEmpty())
                .map(value -> {
                    try {
                        int parsed = Integer.parseInt(value);
                        if (parsed < min || parsed > max) {
                            log.warn("user_activity_setting_out_of_range key={} value={}", key, value);
                            return null;
                        }
                        return parsed;
                    } catch (NumberFormatException ex) {
                        log.warn("user_activity_setting_invalid key={} value={}", key, value);
                        return null;
                    }
                })
                .orElse(null);
    }
}

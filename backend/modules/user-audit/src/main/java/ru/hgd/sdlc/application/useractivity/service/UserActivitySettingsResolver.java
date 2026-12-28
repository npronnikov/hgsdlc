package ru.hgd.sdlc.application.useractivity.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Действующие настройки типа по схеме «значение из БД или дефолт из YAML».
 * Без кэша: горячий путь идёт через {@link UserActivitySettingsCache}.
 */
@Component
@RequiredArgsConstructor
public class UserActivitySettingsResolver {

    static final String KEY_PREFIX = "audit.user_activity.events.";
    static final int MIN_RETENTION_DAYS = 1;
    static final int MAX_RETENTION_DAYS = 3650;

    private static final Logger log = LoggerFactory.getLogger(UserActivitySettingsResolver.class);

    private final AuditUserActivityProperties properties;
    /** null — хранилища настроек в контексте нет: действуют значения из конфигурации. */
    private final SystemSettingStore settingStore;
    private final Set<String> reportedIgnoredKeys = ConcurrentHashMap.newKeySet();

    // Хранилище настроек — необязательная зависимость: в урезанных контекстах (модульные тесты, стенды
    // отдельной роли worker) его бина нет, и журнал работает на значениях из конфигурации
    @Autowired
    public UserActivitySettingsResolver(AuditUserActivityProperties properties, ObjectProvider<SystemSettingStore> settingStore) {
        this(properties, settingStore.getIfAvailable());
    }

    public static String enabledKey(ActivityCategory category) {
        return KEY_PREFIX + category.key() + ".enabled";
    }

    public static String retentionKey(ActivityCategory category) {
        return KEY_PREFIX + category.key() + ".retention_days";
    }

    public CategorySettings resolve(ActivityCategory category) {
        return resolve(category, key -> settingStore == null ? null
                : settingStore.findSetting(key).map(SystemSetting::getSettingValue).orElse(null));
    }

    /**
     * Действующие настройки всех категорий — одним запросом к базе, без кеша. Так читает политику
     * работа, которой она нужна здесь и сейчас: удаление строк по устаревшему сроку хранения необратимо.
     */
    public Map<ActivityCategory, CategorySettings> current() {
        List<String> keys = new ArrayList<>(ActivityCategory.values().length * 2);
        for (ActivityCategory category : ActivityCategory.values()) {
            keys.add(enabledKey(category));
            keys.add(retentionKey(category));
        }
        Map<String, String> values = new HashMap<>();
        if (settingStore != null) {
            for (SystemSetting setting : settingStore.findSettings(keys)) {
                values.put(setting.getSettingKey(), setting.getSettingValue());
            }
        }
        return resolveAll(values::get);
    }

    /** Настройки одной конфигурации — так журнал действует, пока база не прочитана впервые. */
    public Map<ActivityCategory, CategorySettings> configured() {
        return resolveAll(key -> null);
    }

    private Map<ActivityCategory, CategorySettings> resolveAll(Function<String, String> setting) {
        Map<ActivityCategory, CategorySettings> all = new EnumMap<>(ActivityCategory.class);
        for (ActivityCategory category : ActivityCategory.values()) {
            all.put(category, resolve(category, setting));
        }
        return Collections.unmodifiableMap(all);
    }

    private CategorySettings resolve(ActivityCategory category, Function<String, String> setting) {
        AuditUserActivityProperties.CategoryDefaults defaults = properties.defaultsFor(category);
        boolean captureAvailable = category.captureImplemented();
        Boolean enabledOverride = captureAvailable ? readBoolean(enabledKey(category), setting) : null;
        Integer retentionOverride = readInt(retentionKey(category), MIN_RETENTION_DAYS, MAX_RETENTION_DAYS, setting);
        // политика действует и на то, что уже хранится: выключенное или переопределённое до того,
        // как категория стала обязательной, значение не выключает её и не меняет срок
        boolean mandatory = properties.isMandatory(category);
        if (mandatory) {
            if (Boolean.FALSE.equals(enabledOverride)) {
                warnIgnoredOnce(enabledKey(category), "database");
                enabledOverride = null;
            }
            // обязательную категорию не выключает и конфигурация (events.<категория>.enabled)
            if (!defaults.isEnabled()) {
                warnIgnoredOnce(enabledKey(category), "configuration");
            }
            if (retentionOverride != null) {
                warnIgnoredOnce(retentionKey(category), "database");
                retentionOverride = null;
            }
        }
        boolean defaultEnabled = mandatory || defaults.isEnabled();
        int retention = retentionOverride != null ? retentionOverride : defaults.getRetentionDays();
        return new CategorySettings(
                category,
                captureAvailable && (enabledOverride != null ? enabledOverride : defaultEnabled),
                // срок короче заданной границы не действует, откуда бы он ни пришёл
                properties.retentionFloorDays(retention),
                enabledOverride != null,
                retentionOverride != null,
                defaultEnabled,
                properties.retentionFloorDays(defaults.getRetentionDays()),
                captureAvailable,
                mandatory
        );
    }

    /**
     * Значение лежит в базе, пока его не удалят, а настройки периодически сверяются с базой:
     * о каждом значении — одно предупреждение. {@code source} — {@code database} или {@code configuration}.
     */
    private void warnIgnoredOnce(String key, String source) {
        if (reportedIgnoredKeys.add(source + ":" + key)) {
            log.warn("user_activity_setting_ignored key={} reason=mandatory_category{}",
                    key, "configuration".equals(source) ? " source=configuration" : "");
        }
    }

    // значение настройки в журнал приложения не пишется — только ключ: значение лежит в общей таблице
    // настроек, и в нём бывает ключ или токен, оказавшийся под ключом настройки журнала

    private Boolean readBoolean(String key, Function<String, String> setting) {
        String value = stored(setting.apply(key));
        if (value == null) {
            return null;
        }
        if (value.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (value.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        log.warn("user_activity_setting_invalid key={} expected=true|false", key);
        return null;
    }

    private Integer readInt(String key, int min, int max, Function<String, String> setting) {
        String value = stored(setting.apply(key));
        if (value == null) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < min || parsed > max) {
                log.warn("user_activity_setting_out_of_range key={} min={} max={}", key, min, max);
                return null;
            }
            return parsed;
        } catch (NumberFormatException ex) {
            log.warn("user_activity_setting_invalid key={} expected=integer_days", key);
            return null;
        }
    }

    /** Значение настройки без краёв; null — значения в базе нет или оно пусто. */
    private static String stored(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

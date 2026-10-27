package ru.hgd.sdlc.adapters.externalgate;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * База провайдера внешнего гейта: всё, что одинаково для любых интеграций.
 * Здесь живёт каркас конфигурации — парсинг YAML с защитными лимитами и
 * строгая схема корневых ключей. Completion-параметры (mode/timeout/poll
 * interval) — поля адаптера в БД, а не YAML. Провайдер описывает только свою
 * специфику (connection- и job/project-секции, протоколы триггера/опроса/
 * callback/evidence).
 *
 * Провайдер обязан:
 *  - назвать свои корневые ключи в {@link #rootKeys()} (connection всегда разрешён);
 *  - разобрать свои секции в {@link #parseProviderConfig(ru.hgd.sdlc.adapters.externalgate.BaseExternalGateAdapter.RawConfig)};
 *  - вернуть реализацию ProviderConfig, взяв completion-параметры из
 *    {@link Completion} базы.
 */
public abstract class BaseExternalGateAdapter implements ExternalGateProviderPort {

    private static final int CONFIG_YAML_MAX_CHARS = 16_000;

    /** Разобранный YAML до валидации: корневые секции как есть. */
    protected record RawConfig(Map<String, Object> root) {
        public Map<String, Object> section(String name) {
            return asMapValue(root.get(name), name);
        }
    }


    /** Корневые ключи конкретного провайдера (без completion — его база добавляет). */
    protected abstract List<String> rootKeys();

    /** Разбор специфики провайдера: connection/job/project-секции. Бросает ValidationException. */
    protected abstract ProviderConfig parseProviderConfig(RawConfig raw);

    @Override
    public final ProviderConfig parseAndValidate(String configYaml) {
        if (configYaml == null || configYaml.isBlank()) {
            throw new ValidationException("Adapter config YAML is empty");
        }
        if (configYaml.length() > CONFIG_YAML_MAX_CHARS) {
            throw new ValidationException("Adapter config YAML exceeds " + CONFIG_YAML_MAX_CHARS + " chars");
        }
        Object parsed;
        try {
            LoaderOptions loaderOptions = new LoaderOptions();
            // Явные лимиты против YAML-бомб (дефолты snakeyaml меняться могут):
            // aliases и вложенность ограничены, даже если вендор ослабит дефолт
            loaderOptions.setMaxAliasesForCollections(50);
            loaderOptions.setNestingDepthLimit(50);
            loaderOptions.setCodePointLimit(CONFIG_YAML_MAX_CHARS * 4);
            Yaml yaml = new Yaml(new SafeConstructor(loaderOptions));
            parsed = yaml.load(configYaml);
        } catch (Exception ex) {
            throw new ValidationException("Adapter config YAML is invalid: " + ex.getMessage());
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new ValidationException("Adapter config YAML must be a mapping");
        }
        RawConfig raw = new RawConfig(stringKeys((Map<?, ?>) parsed));
        // Схема строгая: посторонние корневые ключи — опечатка конфигурации,
        // молчаливо игнорировать нельзя
        for (String rootKey : raw.root().keySet()) {
            boolean allowed = "connection".equals(rootKey) || rootKeys().contains(rootKey);
            if (!allowed) {
                throw new ValidationException("Unknown root key in adapter config: '" + rootKey
                        + "' (allowed: connection, " + String.join(", ", rootKeys()) + ")."
                        + " Completion settings (mode/timeout/poll interval) are adapter DB fields, not YAML");
            }
        }
        return parseProviderConfig(raw);
    }


    // ───────── хелперы разбора, общие для провайдеров ─────────

    protected static Map<String, Object> asMapValue(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new ValidationException(field + " section is required and must be a mapping");
        }
        return stringKeys(map);
    }

    private static Map<String, Object> stringKeys(Map<?, ?> map) {
        Map<String, Object> result = new TreeMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    protected static String requireText(Map<String, Object> map, String field) {
        Object value = map.get(field.substring(field.indexOf('.') + 1));
        if (value == null || String.valueOf(value).isBlank()) {
            throw new ValidationException(field + " is required");
        }
        return String.valueOf(value).trim();
    }

    @SuppressWarnings("unchecked")
    protected static <E extends Enum<E>> E parseEnum(Object raw, Class<E> type, String field) {
        String value;
        if (raw instanceof Boolean bool) {
            // YAML 1.1 читает голые on/off как boolean — нормализуем обратно
            value = bool ? "ON" : "OFF";
        } else {
            value = String.valueOf(raw).trim().toUpperCase();
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(field + " must be one of " + List.of(type.getEnumConstants()));
        }
    }
}

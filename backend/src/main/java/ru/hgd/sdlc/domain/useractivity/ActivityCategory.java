package ru.hgd.sdlc.domain.useractivity;

/**
 * Переключаемые типы журнала действий: у каждого свой флаг включения и свой срок хранения.
 * Ключ — имя в YAML и в system_settings (snake_case).
 */
public enum ActivityCategory {
    AUTH("auth"),
    USER_MUTATION("user_mutation"),
    SCHEDULER_MUTATION("scheduler_mutation"),
    ASSISTANT("assistant"),
    USER_VIEW("user_view"),
    SECRET_VIEW("secret_view"),
    ADMIN("admin"),
    EXPORT("export"),
    API_KEY_USED("api_key_used"),
    /** Системные события: платформа сделала что-то без прямого действия человека. */
    SYSTEM("system");

    private final String key;

    ActivityCategory(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    /** Ключ того же типа в application.yml, где проект пишет имена через дефис. */
    public String yamlKey() {
        return key.replace('_', '-');
    }

    /**
     * Запись событий этой категории реализована. Переключатель типа без захвата обманывал бы
     * администратора, поэтому такой тип нельзя включить. Сейчас захват есть у всех категорий;
     * механизм остаётся для будущих типов, которые объявят раньше, чем научатся записываться.
     */
    public boolean captureImplemented() {
        return true;
    }

    /** Ищет категорию по ключу в любом написании: snake_case, kebab-case, camelCase, регистр. */
    public static ActivityCategory fromKey(String value) {
        if (value == null) {
            return null;
        }
        String normalized = normalize(value);
        for (ActivityCategory category : values()) {
            if (normalize(category.key).equals(normalized)) {
                return category;
            }
        }
        return null;
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(java.util.Locale.ROOT).replace("-", "_").replace("__", "_");
    }
}

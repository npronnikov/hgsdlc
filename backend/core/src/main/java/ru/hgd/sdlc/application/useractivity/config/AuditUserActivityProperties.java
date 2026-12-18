package ru.hgd.sdlc.application.useractivity.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Дефолты журнала действий из application.yml: на каждый тип — включение и срок хранения.
 * Значение из system_settings перекрывает дефолт в рантайме. Здесь же — куда уходят события
 * (таблица или Kafka) и включён ли читатель топика: адаптеры собираются по этим настройкам.
 */
@Component
@ConfigurationProperties(prefix = "audit.user-activity")
@Getter
@Setter
public class AuditUserActivityProperties {

    static final int DEFAULT_RETENTION_DAYS = 365;
    /** То же, что в application.yml: класс и файл сходятся — это проверяет тест привязки. */
    static final int DEFAULT_MIN_RETENTION_DAYS = 365;

    private int queueCapacity = 10_000;
    /** Сколько событий уходит в хранилище одним батчем, пока нить записи занята. */
    private int batchMaxSize = 500;
    /** Куда уходят события: {@code JDBC} — в таблицу журнала, {@code KAFKA} — в топик. */
    private Sink sink = Sink.JDBC;
    /** Окно, в котором повторный просмотр того же ресурса тем же пользователем не пишется. */
    private int viewCoalesceSeconds = 60;
    private final Kafka kafka = new Kafka();
    /** Инстанс, который записал событие: хост или под. */
    private String sourceNode = detectSourceNode();
    /** Политика по умолчанию: обязательны все категории, кроме ассистента. */
    private static final List<ActivityCategory> DEFAULT_MANDATORY_CATEGORIES = List.of(
            ActivityCategory.AUTH, ActivityCategory.ADMIN, ActivityCategory.EXPORT, ActivityCategory.USER_MUTATION,
            ActivityCategory.SCHEDULER_MUTATION, ActivityCategory.SECRET_VIEW, ActivityCategory.API_KEY_USED,
            ActivityCategory.SYSTEM, ActivityCategory.USER_VIEW);

    /**
     * Категории, которые нельзя выключить и которым нельзя менять срок. Политика развёртывания
     * задаётся конфигурацией: тот, кто может снять её через интерфейс, может её и обойти.
     */
    private List<ActivityCategory> mandatoryCategories = new ArrayList<>(DEFAULT_MANDATORY_CATEGORIES);
    /** Нижняя граница срока хранения для любой категории; 0 — без ограничения. */
    private int minRetentionDays = DEFAULT_MIN_RETENTION_DAYS;
    /** Архив строк перед удалением: каталог для пакетов в формате контракта событий; пусто — без архива. */
    private String archiveDir;
    /**
     * Локальный буфер на диске для событий, которые не удалось записать к моменту остановки;
     * пусто — буфер выключен, и тогда такие события теряются (с записью в журнале приложения).
     */
    private String spoolDir;
    /** Квота журнала в строках; 0 — без квоты. */
    private long storageMaxRows = 0;
    /** Доля квоты, на которой поднимается предупреждение. */
    private int storageWarnPercent = 80;
    /** Доля квоты, на которой старейшие строки принудительно архивируются и удаляются. */
    private int storageForcePercent = 95;

    /**
     * Ключ хеша строк журнала (HMAC-SHA256). Пусто — хеш без ключа (SHA-256), его пересчитает всякий,
     * у кого есть запись в базу. Ключ, заданный позже, не ломает проверку строк, записанных раньше.
     */
    private String chainKey;
    /** Прежние ключи: ими сверяют строки, записанные до смены ключа; на запись они не влияют. */
    private List<String> chainPreviousKeys = new ArrayList<>();
    /**
     * Срок аренды фоновой работы журнала (очистка, проверка целостности) в секундах: пока он не истёк,
     * работу не начнёт другой экземпляр; остановленный экземпляр освобождает аренду не дольше чем за срок.
     */
    private int jobLeaseSeconds = 600;

    /** Не более одного события на API-ключ за окно, иначе журнал забьют опросы CI. */
    private int apiKeyCoalesceSeconds = 60;

    /**
     * Сколько отказов подряд открывают серию недоступности компонента (хранилище журнала, агент,
     * провайдер SCM, адаптер внешнего гейта, цель вебхука). Меньше отказов до ближайшего успеха
     * серией не считаются.
     */
    private int componentFailureThreshold = 1;

    /**
     * Адреса или CIDR обратных прокси, которым доверяем X-Forwarded-For при определении
     * IP пользователя. Пусто — IP берётся из соединения с бэкендом, то есть за прокси
     * в журнал попадает его адрес.
     */
    private List<String> trustedProxies = new ArrayList<>();

    private Map<String, CategoryDefaults> events = new LinkedHashMap<>();

    public AuditUserActivityProperties() {
        // год для всех типов: журнал переживает инцидент, о котором узнают не сразу
        for (ActivityCategory category : ActivityCategory.values()) {
            defaults(category, true, DEFAULT_RETENTION_DAYS);
        }
    }

    /** Имя узла из переменной окружения, иначе — имя хоста: без него узлы в журнале не различить. */
    private static String detectSourceNode() {
        String fromEnvironment = System.getenv("HOSTNAME");
        if (fromEnvironment != null && !fromEnvironment.isBlank()) {
            return fromEnvironment;
        }
        try {
            String hostName = InetAddress.getLocalHost().getHostName();
            return hostName == null || hostName.isBlank() ? "localhost" : hostName;
        } catch (UnknownHostException noHostName) {
            return "localhost";
        }
    }

    /** Пустое значение — узел не задан: берём имя узла, которое знает операционная система. */
    public void setSourceNode(String sourceNode) {
        this.sourceNode = sourceNode == null || sourceNode.isBlank() ? detectSourceNode() : sourceNode;
    }

    /** Порог не ниже единицы: нулевой открывал бы серию без единого отказа. */
    public int effectiveComponentFailureThreshold() {
        return Math.max(1, componentFailureThreshold);
    }

    public boolean isMandatory(ActivityCategory category) {
        return category != null && mandatoryCategories.contains(category);
    }

    /** Срок с учётом нижней границы: короче заданного в настройках он быть не может. */
    public int retentionFloorDays(int retentionDays) {
        return Math.max(retentionDays, Math.max(0, minRetentionDays));
    }

    /** Способ записи событий журнала. */
    public enum Sink {
        JDBC,
        KAFKA
    }

    @Getter
    @Setter
    public static class Kafka {
        /** Топик, в который адаптер записи публикует события и из которого их читает адаптер чтения. */
        private String topic = "user-activity-events";
        private final Consumer consumer = new Consumer();

        @Getter
        @Setter
        public static class Consumer {
            /** Чтение событий из топика и запись их в базу — режим отдельного сервиса аудита. */
            private boolean enabled = false;
            private String groupId = "user-activity-audit";
        }
    }

    /** Ключ в YAML может быть записан и через дефис, и через подчёркивание. */
    public CategoryDefaults defaultsFor(ActivityCategory category) {
        for (Map.Entry<String, CategoryDefaults> entry : events.entrySet()) {
            if (ActivityCategory.fromKey(entry.getKey()) == category) {
                return entry.getValue();
            }
        }
        CategoryDefaults fallback = new CategoryDefaults();
        fallback.setEnabled(true);
        fallback.setRetentionDays(90);
        return fallback;
    }

    private void defaults(ActivityCategory category, boolean enabled, int retentionDays) {
        CategoryDefaults defaults = new CategoryDefaults();
        defaults.setEnabled(enabled);
        defaults.setRetentionDays(retentionDays);
        // Ключ как в YAML: значения из application.yml заменяют дефолт, а не дублируют его
        events.put(category.yamlKey(), defaults);
    }

    @Getter
    @Setter
    public static class CategoryDefaults {
        private boolean enabled = true;
        private int retentionDays = 90;
    }

    static String normalizeKey(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    }
}

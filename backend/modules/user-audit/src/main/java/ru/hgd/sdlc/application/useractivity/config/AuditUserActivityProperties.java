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
 * Настройки журнала действий (префикс {@code user-audit}). Дефолты и имена переменных окружения живут здесь,
 * в модуле журнала: общий application.yml их больше не дублирует. Переменная окружения соответствует ключу
 * {@code user-audit.<ключ>} по правилу Spring Boot: дефисы и точки заменяются подчёркиванием, буквы
 * приводятся к верхнему регистру — {@code user-audit.sink} читается из {@code USER_AUDIT_SINK}.
 *
 * <p>Группы настроек:
 * <ul>
 *   <li>куда уходят события: {@code sink} — в таблицу {@code audit.user_activity_events} или в топик
 *       Kafka ({@code kafka.topic}); соединение с кластером — стандартные ключи Spring Kafka
 *       {@code user-audit.kafka.*} ({@link ru.hgd.sdlc.bootstrap.UserAuditKafka}); события всегда
 *       записываются после коммита операции, отдельной транзакцией писателя;</li>
 *   <li>очередь писателя: {@code queue-capacity}, {@code batch-max-size}, {@code shutdown-flush-millis};</li>
 *   <li>слияние повторов: {@code api-key-coalesce-seconds};</li>
 *   <li>политика ведения: {@code mandatory-categories}, {@code min-retention-days},
 *       {@code allow-empty-mandatory-categories} — обязательные категории нельзя выключить и им нельзя
 *       менять срок, срок любой категории не ниже границы; политика задаётся конфигурацией, а не
 *       интерфейсом;</li>
 *   <li>хранение: {@code archive-dir}, {@code purge-without-archive},
 *       квота {@code storage-max-rows} с порогами {@code storage-warn-percent} и
 *       {@code storage-force-percent}, каталог {@code state-dir} локального состояния доставки;</li>
 *   <li>аренда фоновой работы {@code job-lease-seconds};</li>
 *   <li>источник события и адрес пользователя: {@code source-node}, {@code trusted-proxies};</li>
 *   <li>на каждый тип — включение и срок хранения в {@code events}; значение из {@code system_settings}
 *       перекрывает их в рантайме.</li>
 * </ul>
 *
 * <p>В application.yml остаются записи карты {@code events.<тип>.*}: байндер переносит в карту
 * переменную окружения только по именам, перечисленным в файле. Расписания фоновой работы читает не этот
 * класс, а планировщик ({@code SchedulerTimingDefaults}): {@code cleanup-cron}, переменная
 * {@code USER_AUDIT_CLEANUP_CRON}; задача идёт на одном экземпляре (Control Plane).
 */
@Component
@ConfigurationProperties(prefix = "user-audit")
@Getter
@Setter
public class AuditUserActivityProperties {

    static final int DEFAULT_RETENTION_DAYS = 365;
    /** Нижняя граница срока по умолчанию — год: срок короче заданного в настройках он быть не может. */
    static final int DEFAULT_MIN_RETENTION_DAYS = 365;
    /**
     * Имя узла определяется один раз на JVM, а не на каждый экземпляр: экземпляр создаётся при старте каждого
     * контекста Spring, а на хосте, чьё имя не разрешается через DNS, {@link InetAddress#getLocalHost()} ждёт
     * таймаута резолвера на каждом вызове.
     */
    private static final String DETECTED_SOURCE_NODE = detectSourceNode();

    /** Очередь записи событий после коммита; при переполнении событие теряется сосчитанным ({@code queue_full}). */
    private int queueCapacity = 10_000;
    /** Сколько событий уходит в хранилище одним батчем, пока нить записи занята. */
    private int batchMaxSize = 500;
    /**
     * Куда уходят события: {@code JDBC} — в таблицу журнала, {@code KAFKA} — в топик. События всегда
     * записываются после коммита операции, отдельной транзакцией писателя.
     * Переменная окружения: {@code USER_AUDIT_SINK}.
     */
    private Sink sink = Sink.JDBC;
    private final Kafka kafka = new Kafka();
    /**
     * Инстанс, который записал событие: хост или под — попадает в каждое событие журнала.
     * Пусто — имя контейнера или хоста, на котором работает экземпляр.
     * Переменная окружения: {@code USER_AUDIT_SOURCE_NODE}.
     */
    private String sourceNode = DETECTED_SOURCE_NODE;
    /** Политика по умолчанию: обязательны все категории, кроме ассистента. */
    private static final List<ActivityCategory> DEFAULT_MANDATORY_CATEGORIES = List.of(
            ActivityCategory.AUTH, ActivityCategory.ADMIN, ActivityCategory.EXPORT, ActivityCategory.USER_MUTATION,
            ActivityCategory.API_KEY_USED,
            ActivityCategory.SYSTEM, ActivityCategory.USER_VIEW);

    /**
     * Категории, которые нельзя выключить и которым нельзя менять срок. Политика развёртывания
     * задаётся конфигурацией: тот, кто может снять её через интерфейс, может её и обойти. По умолчанию
     * обязательны все категории, кроме ассистента. Пустая переменная снимает эту часть политики;
     * пустой список с профилем {@code prod} экземпляр не стартует, пока это не разрешено явно
     * ({@code allow-empty-mandatory-categories}).
     * Переменная окружения: {@code USER_AUDIT_MANDATORY_CATEGORIES}.
     */
    private List<ActivityCategory> mandatoryCategories = new ArrayList<>(DEFAULT_MANDATORY_CATEGORIES);
    /**
     * Нижняя граница срока хранения для любой категории; 0 — без ограничения.
     * Переменная окружения: {@code USER_AUDIT_MIN_RETENTION_DAYS}.
     */
    private int minRetentionDays = DEFAULT_MIN_RETENTION_DAYS;
    /**
     * Архив строк перед удалением: каталог для пакетов в формате контракта событий. Пусто — архив
     * не ведётся, и тогда удаление строк зависит от {@code purge-without-archive}.
     * Переменная окружения: {@code USER_AUDIT_ARCHIVE_DIR}.
     */
    private String archiveDir = "";
    /**
     * Удалять истёкшие строки, когда архив не задан. null — умолчание зависит от профиля: с {@code prod}
     * очистка без архивной копии не выполняется (строки остаются, в журнале приложения — предупреждение),
     * без него — выполняется. Явное значение действует в любом профиле.
     * Переменная окружения: {@code USER_AUDIT_PURGE_WITHOUT_ARCHIVE}.
     */
    private Boolean purgeWithoutArchive;
    /**
     * Принимать пустой список обязательных категорий с профилем {@code prod}: экземпляр с ним не стартует,
     * пока это не разрешено явно. null — с профилем {@code prod} не принимается, без него — принимается.
     * Переменная окружения: {@code USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES}.
     */
    private Boolean allowEmptyMandatoryCategories;
    /**
     * Каталог локального состояния доставки журнала: в нём лежит метка запуска писателя — единственное
     * свидетельство потерь при падении процесса (дискового буфера у журнала нет) и место, где
     * сохраняется итог сбоя, не записанный в недоступное хранилище при остановке. Каталог должен
     * переживать перезапуск процесса; в контейнере это том, а не временный каталог его файловой системы.
     * Пусто — без метки: некорректная остановка остаётся без отчёта.
     * Переменная окружения: {@code USER_AUDIT_STATE_DIR}.
     */
    private String stateDir = defaultStateDir();
    /**
     * Квота журнала в строках; 0 — без квоты. На первом пороге ({@code storage-warn-percent})
     * поднимается предупреждение, на втором ({@code storage-force-percent}) старейшие строки уходят
     * в архив и удаляются, но не моложе границы срока хранения.
     * Переменная окружения: {@code USER_AUDIT_STORAGE_MAX_ROWS}.
     */
    private long storageMaxRows = 0;
    /** Доля квоты, на которой поднимается предупреждение. */
    private int storageWarnPercent = 80;
    /** Доля квоты, на которой старейшие строки принудительно архивируются и удаляются. */
    private int storageForcePercent = 95;

    /**
     * Срок аренды фоновой работы журнала (очистка) в секундах: пока он не истёк,
     * работу не начнёт другой экземпляр; остановленный экземпляр освобождает аренду не дольше чем за срок.
     */
    private int jobLeaseSeconds = 600;

    /**
     * Сколько времени остановка досылаёт очередь в хранилище, которое не принимает запись. По умолчанию
     * десять секунд — меньше времени, которое оркестратор даёт процессу на завершение.
     */
    private long shutdownFlushMillis = 10_000;

    /** Не более одного события на API-ключ за окно, иначе журнал забьют опросы CI. */
    private int apiKeyCoalesceSeconds = 60;

    /**
     * Адреса или CIDR обратных прокси, которым доверяем X-Forwarded-For при определении
     * IP пользователя: для запроса от такого адреса в журнал идёт крайний правый адрес заголовка —
     * его дописывает сам прокси, всё левее мог подделать клиент. Пусто — IP берётся из соединения
     * с бэкендом, то есть за прокси в журнал попадает его адрес.
     * Переменная окружения: {@code USER_AUDIT_TRUSTED_PROXIES}.
     */
    private List<String> trustedProxies = new ArrayList<>();

    /**
     * Дефолты на каждый тип — включение и срок хранения в днях; в рантайме их перекрывает ключ
     * {@code audit.user_activity.events.<тип>.enabled} или {@code .retention_days} из system_settings.
     * Ключ — имя типа через дефис, как в YAML. Те же записи остаются в application.yml: байндер
     * переносит в карту переменные {@code USER_AUDIT_EVENTS_<ТИП>_ENABLED} и
     * {@code ..._RETENTION_DAYS} только по именам, перечисленным в файле.
     */
    private Map<String, CategoryDefaults> events = new LinkedHashMap<>();

    public AuditUserActivityProperties() {
        // год для всех типов: журнал переживает инцидент, о котором узнают не сразу
        for (ActivityCategory category : ActivityCategory.values()) {
            defaults(category, true, DEFAULT_RETENTION_DAYS);
        }
    }

    /**
     * Каталог состояния доставки по умолчанию — во временном каталоге Java. Он не переживает
     * пересоздание контейнера, поэтому в поставке каталог задают переменной окружения.
     */
    private static String defaultStateDir() {
        return System.getProperty("java.io.tmpdir") + "/hgsdlc-user-activity";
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
        this.sourceNode = sourceNode == null || sourceNode.isBlank() ? DETECTED_SOURCE_NODE : sourceNode;
    }

    public boolean isMandatory(ActivityCategory category) {
        return category != null && mandatoryCategories.contains(category);
    }

    /** Срок с учётом нижней границы: короче заданного в настройках он быть не может. */
    public int retentionFloorDays(int retentionDays) {
        return Math.max(retentionDays, Math.max(0, minRetentionDays));
    }

    /**
     * Удалять ли истёкшие строки без архивной копии. Явное значение действует в любом профиле; без него
     * в {@code prod} копия обязательна — удаление без неё молча оставляло бы журнал без архивной части.
     *
     * @param production действует ли профиль {@code prod}
     */
    public boolean effectivePurgeWithoutArchive(boolean production) {
        return purgeWithoutArchive != null ? purgeWithoutArchive : !production;
    }

    /**
     * Допускается ли пустой список обязательных категорий. Явное значение действует в любом профиле;
     * без него {@code prod} с пустым списком не стартует — иначе политика снималась бы переменной окружения.
     *
     * @param production действует ли профиль {@code prod}
     */
    public boolean effectiveAllowEmptyMandatoryCategories(boolean production) {
        return allowEmptyMandatoryCategories != null ? allowEmptyMandatoryCategories : !production;
    }

    /** Способ записи событий журнала. */
    public enum Sink {
        JDBC,
        KAFKA
    }

    @Getter
    @Setter
    public static class Kafka {
        /**
         * Топик, в который адаптер записи публикует события и из которого их читает отдельный процесс аудита
         * ({@code JournalConsumerApplication}). Единственный собственный ключ журнала в блоке
         * {@code user-audit.kafka.*}; остальные ключи блока — стандартные {@code KafkaProperties}.
         * Переменная окружения: {@code USER_AUDIT_KAFKA_TOPIC}.
         */
        private String topic = "user-activity-events";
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

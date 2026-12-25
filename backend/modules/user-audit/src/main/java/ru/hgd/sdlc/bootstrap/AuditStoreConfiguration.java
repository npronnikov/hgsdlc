package ru.hgd.sdlc.bootstrap;

import com.zaxxer.hikari.HikariDataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.application.useractivity.config.AuditStoreProperties;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Подключение журнала действий к его базе — отдельное от подключений платформы. По умолчанию это
 * та же база (схема {@code audit}); переменные {@code USER_AUDIT_DB_URL}, {@code USER_AUDIT_DB_USERNAME},
 * {@code USER_AUDIT_DB_PASSWORD} ({@link AuditStoreProperties}) переносят журнал на отдельную физическую
 * базу без изменения кода. Схему журнала ведёт свой changelog со своей историей миграций.
 * <p>
 * На PostgreSQL у журнала два пула соединений: запись с коротким пределом и чтение с долгим
 * ({@link AuditStore}); миграция идёт третьим, только на время открытия, — без пределов: она ждёт
 * блокировки changelog за другим экземпляром и сама проходит по всему журналу.
 * <p>
 * Недоступная база журнала не останавливает запуск: хранилище собирается без обращения к базе и
 * открывается в фоне с повторами, пока база не вернётся.
 * <p>
 * Права на строки журнала разделены: роль приложения читает и вставляет, удаляет — роль очистки
 * ({@code USER_AUDIT_DB_MAINTENANCE_URL}, {@code USER_AUDIT_DB_MAINTENANCE_USERNAME}, {@code USER_AUDIT_DB_MAINTENANCE_PASSWORD}).
 * Когда она задана, открывается третий, маленький пул, и удаление идёт на нём; без неё — пулом чтения,
 * ролью приложения.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuditStoreProperties.class)
public class AuditStoreConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuditStoreConfiguration.class);

    /** История миграций журнала — своя таблица: в общей с платформой базе она не пересекается с историей платформы. */
    static final String CHANGE_LOG = "db/changelog/audit/db.changelog-audit.yaml";
    static final String CHANGE_LOG_TABLE = "audit_databasechangelog";

    /**
     * Хранилище журнала собирается без обращения к базе: недоступная в момент старта база журнала не
     * останавливает приложение. Открытие — соединение, миграция и проверка схемы — идёт в фоновой нити
     * с повторами ({@link AuditStore#start()}); пока оно не удалось, чтение журнала отвечает 503,
     * а запись ждёт в очереди писателя.
     */
    @Bean(initMethod = "start", destroyMethod = "close")
    @Primary
    public AuditStore auditStore(AuditStoreProperties properties, DataSourceProperties platform, Environment environment) {
        boolean separate = notBlank(properties.getUrl());
        String url = separate ? properties.getUrl().strip() : platform.getUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("The activity journal store has no database: set USER_AUDIT_DB_URL or DB_URL");
        }
        String username = separate && notBlank(properties.getUsername())
                ? properties.getUsername().strip() : platform.getUsername();
        String password = separate && notBlank(properties.getPassword()) ? properties.getPassword() : platform.getPassword();
        String driver = separate && notBlank(properties.getDriverClassName())
                ? properties.getDriverClassName().strip() : platform.getDriverClassName();
        // раньше пулов: неполная роль очистки — ошибка запуска, и соединения журнала не открываются
        HikariDataSource purge = purgePool(properties, driver);
        boolean postgresql = url.startsWith("jdbc:postgresql:");
        HikariDataSource writes = pool("user-activity-journal", url, username, password, driver, properties);
        HikariDataSource reads = null;
        if (postgresql) {
            // запись идёт только нитью писателя; её соединения не висят на сокете и на блокировке дольше
            // короткого предела. Чтение и фоновая работа живут на втором пуле с долгим пределом: их агрегаты
            // читают всю таблицу, и короткий предел записи отменял бы их на большом журнале.
            reads = pool("user-activity-journal-reading", url, username, password, driver, properties);
            // бюджет соединений журнала общий: пул записи и пул чтения делят заданное число пополам,
            // и экземпляр открывает к базе столько же соединений, сколько открывал с одним пулом
            writes.setMaximumPoolSize(writePoolSize(properties.getMaximumPoolSize()));
            reads.setMaximumPoolSize(readingPoolSize(properties.getMaximumPoolSize()));
            bound(writes, Math.max(250, properties.getQueryTimeoutMillis()));
            bound(reads, Math.max(properties.getQueryTimeoutMillis(), properties.getMaintenanceTimeoutMillis()));
            warnIfUrlOverridesLimits(url);
        }
        AuditStore store = postgresql
                ? AuditStore.open(writes, reads, purge, properties.getReadTimeoutMillis())
                : purge == null ? AuditStore.open(writes)
                : AuditStore.open(writes, writes, purge, properties.getReadTimeoutMillis());
        // миграции у ролей без права менять схему выключены тем же флагом, что и у платформы
        boolean migrate = environment.getProperty("spring.liquibase.enabled", Boolean.class, true);
        String contexts = environment.getProperty("spring.liquibase.contexts");
        return store.opening(() -> prepare(store, url, username, password, driver, properties, separate, postgresql,
                migrate, contexts, purge));
    }

    /** Пул роли очистки мал: удаление порции идёт на одном соединении, аренда и подсчёт квоты — не больше двух. */
    public static final int PURGE_POOL_SIZE = 2;

    /**
     * Роль очистки — учётная запись, которой дано удалять строки журнала (роль приложения их не удаляет):
     * {@code USER_AUDIT_DB_MAINTENANCE_URL}, {@code _USERNAME}, {@code _PASSWORD}. Не задана — null, удаление
     * идёт ролью приложения, как прежде. Адрес без имени — ошибка запуска, а не молчливая отказанная очистка.
     */
    private static HikariDataSource purgePool(AuditStoreProperties properties, String driver) {
        boolean named = notBlank(properties.getMaintenanceUsername()) || notBlank(properties.getMaintenancePassword());
        if (!notBlank(properties.getMaintenanceUrl())) {
            if (named) {
                throw new IllegalStateException("The activity journal purge role has no database: set USER_AUDIT_DB_MAINTENANCE_URL"
                        + " or clear USER_AUDIT_DB_MAINTENANCE_USERNAME and USER_AUDIT_DB_MAINTENANCE_PASSWORD");
            }
            return null;
        }
        if (!notBlank(properties.getMaintenanceUsername())) {
            throw new IllegalStateException("The activity journal purge role has no user: set USER_AUDIT_DB_MAINTENANCE_USERNAME");
        }
        HikariDataSource purge = pool("user-activity-journal-maintenance", properties.getMaintenanceUrl().strip(),
                properties.getMaintenanceUsername().strip(), properties.getMaintenancePassword(), driver, properties);
        purge.setMaximumPoolSize(PURGE_POOL_SIZE);
        // удаление порции с её архивом и подсчёт квоты — фоновая работа: тот же долгий предел, что у чтения
        bound(purge, Math.max(properties.getQueryTimeoutMillis(), properties.getMaintenanceTimeoutMillis()));
        warnIfUrlOverridesLimits(properties.getMaintenanceUrl());
        return purge;
    }

    /** Открывает хранилище: ведёт схему журнала либо (без права менять её) проверяет готовность базы. */
    private static void prepare(AuditStore store, String url, String username, String password, String driver,
                                AuditStoreProperties properties, boolean separate, boolean postgresql,
                                boolean migrate, String contexts, HikariDataSource purge) {
        if (migrate) {
            if (postgresql) {
                // миграция ждёт блокировки changelog за другим экземпляром и сама заполняет индекс ссылок
                // по всему журналу: её соединения — без пределов записи и чтения
                try (HikariDataSource migration = pool("user-activity-journal-migration", url, username, password,
                        driver, properties)) {
                    migration.setMaximumPoolSize(2);
                    apply(migration, CHANGE_LOG, contexts);
                }
            } else {
                apply(store.pool(), CHANGE_LOG, contexts);
            }
        } else {
            reachable(store);
        }
        if (purge != null) {
            purgeRoleReady(purge, postgresql);
        }
        log.info("user_activity_store_ready location={} migrations={} purge_role={} write_timeout_ms={} read_timeout_ms={}"
                        + " maintenance_timeout_ms={}", describe(url, separate), migrate ? "applied" : "skipped",
                purge == null ? "application_role" : "configured",
                postgresql ? Math.max(250, properties.getQueryTimeoutMillis()) : 0, properties.getReadTimeoutMillis(),
                postgresql ? Math.max(properties.getQueryTimeoutMillis(), properties.getMaintenanceTimeoutMillis()) : 0);
    }

    /** Половина бюджета соединений — записи, но не меньше двух. */
    public static int writePoolSize(int configured) {
        return Math.max(2, (Math.max(2, configured) + 1) / 2);
    }

    /** Другая половина — чтению и фоновой работе, но не меньше двух. */
    public static int readingPoolSize(int configured) {
        return Math.max(2, Math.max(2, configured) - writePoolSize(configured));
    }

    /** Пул журнала с общими для записи и чтения настройками: размер, ожидание подключения, учётные данные. */
    private static HikariDataSource pool(String name, String url, String username, String password, String driver,
                                         AuditStoreProperties properties) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(name);
        pool.setJdbcUrl(url);
        pool.setUsername(username);
        if (password != null) {
            pool.setPassword(password);
        }
        if (notBlank(driver)) {
            pool.setDriverClassName(driver);
        }
        pool.setMaximumPoolSize(Math.max(2, properties.getMaximumPoolSize()));
        pool.setConnectionTimeout(Math.max(250, properties.getConnectionTimeoutMillis()));
        return pool;
    }

    /**
     * Обращение к базе не висит на сокете дольше предела запроса и на самом запросе дольше предела:
     * сокет — с запасом, чтобы сервер успел сообщить причину отмены, а не клиент оборвал соединение.
     * Батч строк уходит одним многострочным оператором: писатель журнала кладёт события батчами.
     * Параметры в адресе подключения перекрывают эти значения — см. {@link #warnIfUrlOverridesLimits}.
     */
    public static void bound(HikariDataSource pool, long statementTimeoutMillis) {
        pool.addDataSourceProperty("socketTimeout", String.valueOf((statementTimeoutMillis + 2_999) / 1_000));
        pool.addDataSourceProperty("options", "-c statement_timeout=" + statementTimeoutMillis);
        pool.addDataSourceProperty("reWriteBatchedInserts", "true");
    }

    /** Адрес с собственными {@code options} или {@code socketTimeout} перекрывает пределы пула: защита не действует. */
    public static boolean urlOverridesLimits(String url) {
        return url.toLowerCase(java.util.Locale.ROOT).matches("(?s).*[?&;](options|sockettimeout)=.*");
    }

    private static void warnIfUrlOverridesLimits(String url) {
        if (urlOverridesLimits(url)) {
            log.warn("user_activity_store_limits_overridden reason=url_carries_options_or_socket_timeout"
                    + " hint=remove them from USER_AUDIT_DB_URL to let the journal bound its queries");
        }
    }

    /**
     * Ведёт схему журнала: тот же changelog на любой базе журнала. На свежей базе таблицы создаются
     * сразу в схеме {@code audit}; базу, где журнал вёл прежний выпуск в основной схеме, changelog
     * переносит сам (см. {@code audit-006}).
     */
    static void migrate(DataSource store) {
        apply(store, CHANGE_LOG, null);
    }

    /** Тот же запуск с заданным файлом changelog — так проверяют повторное применение одного файла. */
    static void apply(DataSource store, String changelog, String contexts) {
        try (Connection connection = store.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDatabaseChangeLogTableName(CHANGE_LOG_TABLE);
            database.setDatabaseChangeLogLockTableName(CHANGE_LOG_TABLE + "_lock");
            // закрытие Liquibase закрывает и подключение базы: второго закрытия H2 не прощает
            try (Liquibase liquibase = new Liquibase(changelog, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(notBlank(contexts) ? new Contexts(contexts) : new Contexts(), new LabelExpression());
            }
        } catch (SQLException | LiquibaseException ex) {
            throw new IllegalStateException("Could not prepare the activity journal store: " + reason(ex), ex);
        }
    }

    /**
     * Первое, чего не хватает записи журнала в этой базе: null — всё на месте. Проверяются таблицы и
     * права, нужные всякому пишущему узлу (роль рабочего узла не чистит журнал и прав очистки не имеет).
     */
    static final String SHAPE_SQL = "SELECT CASE"
            + " WHEN to_regclass('audit.user_activity_events') IS NULL THEN 'table audit.user_activity_events is missing'"
            + " WHEN to_regclass('audit.user_activity_event_refs') IS NULL THEN 'table audit.user_activity_event_refs is missing'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_events', 'INSERT')"
            + " THEN 'the role has no INSERT on audit.user_activity_events'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_event_refs', 'INSERT')"
            + " THEN 'the role has no INSERT on audit.user_activity_event_refs'"
            + " WHEN to_regclass('audit.user_activity_quarantine') IS NULL THEN 'table audit.user_activity_quarantine is missing'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_quarantine', 'INSERT')"
            + " THEN 'the role has no INSERT on audit.user_activity_quarantine'"
            + " WHEN NOT has_sequence_privilege(current_user, 'audit.user_activity_event_seq', 'USAGE')"
            + " THEN 'the role has no USAGE on audit.user_activity_event_seq'"
            + " ELSE NULL END";

    /**
     * Схему ведёт другой экземпляр: пока база не отвечает, хранилище остаётся недоступным и открытие
     * повторяется. Отвечающая база с неполной схемой открывается, и её готовность принимать запись журнала
     * называется вслух. Узел продолжает работу — отказ журнала не останавливает операции, и события ждут
     * хранилища в очереди, — но без таблиц или прав каждое событие на нём падает и, переполнив очередь,
     * теряется: это ошибка в журнале приложения с именем того, чего не хватает, а не молчаливая потеря.
     * На PostgreSQL проверяются таблицы и права роли; на прочих базах — только ответ базы.
     */
    private static void reachable(AuditStore store) {
        // прямой пул: источник хранилища до открытия закрыт
        try (Connection connection = store.pool().getConnection()) {
            if (!connection.isValid(5)) {
                throw new IllegalStateException("The activity journal store is unreachable");
            }
            if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
                return;
            }
            try (java.sql.Statement statement = connection.createStatement();
                 java.sql.ResultSet rows = statement.executeQuery(SHAPE_SQL)) {
                rows.next();
                String problem = rows.getString(1);
                if (problem != null) {
                    log.error("user_activity_store_not_ready problem={} "
                            + "hint=let the database owner run the journal changelog and re-run deploy/sql/app-role.sh;"
                            + " until then journal events of this node wait in the retry queue and are lost on overflow",
                            problem);
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("The activity journal store is unreachable: " + reason(ex), ex);
        }
    }

    /** Чего роли очистки не хватает, чтобы провести очистку: null — всё на месте. */
    static final String PURGE_PRIVILEGE_SQL = "SELECT CASE"
            + " WHEN NOT has_schema_privilege(current_user, 'audit', 'USAGE') THEN 'the role has no USAGE on schema audit'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_events', 'SELECT')"
            + " THEN 'the role has no SELECT on audit.user_activity_events'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_events', 'DELETE')"
            + " THEN 'the role has no DELETE on audit.user_activity_events'"
            + " WHEN NOT has_table_privilege(current_user, 'audit.user_activity_job_lease', 'UPDATE')"
            + " THEN 'the role has no UPDATE on audit.user_activity_job_lease'"
            + " ELSE NULL END";

    /**
     * Роль очистки доступна и может удалять. Недоступная или неполноправная роль не останавливает открытие
     * хранилища — журнал читается и пишется ролью приложения, — но очистка будет отказана при каждом
     * запуске, поэтому причина называется в журнале приложения здесь, а не ждёт первого запуска.
     */
    private static void purgeRoleReady(HikariDataSource purge, boolean postgresql) {
        try (Connection connection = purge.getConnection()) {
            if (!connection.isValid(5)) {
                throw new IllegalStateException("The activity journal purge role is unreachable");
            }
            if (postgresql) {
                try (java.sql.Statement statement = connection.createStatement();
                     java.sql.ResultSet rows = statement.executeQuery(PURGE_PRIVILEGE_SQL)) {
                    rows.next();
                    if (rows.getString(1) != null) {
                        throw new IllegalStateException(rows.getString(1));
                    }
                }
            }
        } catch (SQLException | IllegalStateException notReady) {
            log.error("user_activity_purge_role_not_ready problem={} hint=re-run deploy/sql/app-role.sh with the"
                    + " maintenance user: until then every cleanup run is refused and expired rows stay in the journal",
                    reason(notReady));
        }
    }

    private static String reason(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        int lineEnd = message.indexOf('\n');
        return lineEnd < 0 ? message : message.substring(0, lineEnd);
    }

    /** Адрес без учётных данных (данные пользователя, параметры после базы и «;»): его читают те, кому они не предназначены. */
    public static String describe(String url, boolean separate) {
        if (!separate) {
            return "the platform database, schema audit";
        }
        String location = url.replaceAll("[?;].*", "");
        return location.replaceAll("//[^/@]*@", "//***@");
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

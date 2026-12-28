package ru.hgd.sdlc.adapters.persistence.useractivity;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

/**
 * Подключение журнала действий к его базе: свои пулы, свои {@link JdbcTemplate} и свои транзакции —
 * отдельные от подключений бизнес-операций. Каждый адаптер журнала берёт их отсюда.
 * <p>
 * Собирается без обращения к базе: недоступная в момент старта база журнала не останавливает
 * приложение. Открытие — соединение, миграция схемы и её проверка ({@link #opening}) — идёт в фоновой
 * нити с повторами ({@link #start()}); пока оно не удалось, хранилище отвечает «недоступно»: чтение
 * журнала — отказом 503, запись — очередью повтора писателя. Открывшееся хранилище будит писателя
 * ({@link #onReady}). Отказ уже открытого хранилища здесь не отслеживается: его видят читатели и писатель.
 * <p>
 * Запись и чтение живут на разных пулах с разными пределами. Чтение страницы, поиск и подсчёт
 * ограничены пределом читателя; фоновая работа — очистка, аренда — своим, долгим:
 * её агрегаты идут по всей таблице, и короткий предел записи отменял бы их на большом журнале.
 * Когда пул один (встроенная база, тесты), пределы общие. Права ролей разделены: чтение и вставку
 * делает роль приложения, удаление строк — роль очистки (третий, маленький пул {@link #purgesWithMaintenanceRole()});
 * без неё фоновая работа идёт пулом чтения, то есть ролью приложения.
 * <p>
 * Не выставляется бином {@code DataSource}, {@code JdbcTemplate} или менеджера транзакций: такие
 * бины отключили бы автоконфигурацию платформы (она создаёт свои, только если таких нет) и сделали
 * бы неоднозначным их внедрение по типу в остальных модулях.
 */
public final class AuditStore implements UserActivityStoreTransactions, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AuditStore.class);
    private static final String EMBEDDED_URL = "jdbc:h2:";
    private static final String NOT_OPENED = "not opened yet";

    private final HikariDataSource pool;
    /** Пул чтения и фоновой работы; null — те же соединения, что у записи. */
    private final HikariDataSource readingPool;
    /** Пул роли очистки — отдельные учётные данные с правом удалять строки; null — очистка идёт пулом чтения. */
    private final HikariDataSource purgePool;
    private final DataSource dataSource;
    private final DataSource readingSource;
    private final JdbcTemplate jdbc;
    private final JdbcTemplate reads;
    private final JdbcTemplate maintenance;
    private final JdbcTransactionManager transactions;
    private final JdbcTransactionManager purgeTransactions;
    private final TransactionTemplate transaction;
    private final TransactionTemplate maintenanceTransaction;
    private final UserActivityStoreTransactions maintenanceTransactions = new UserActivityStoreTransactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return maintenanceTransaction.execute(status -> work.get());
        }

        @Override
        public boolean purgesWithMaintenanceRole() {
            return purgePool != null;
        }
    };

    /** Что делает хранилище готовым; null — открывать нечего, хранилище готово сразу. */
    private volatile Runnable opening;
    /** null — хранилище открыто; иначе — почему оно недоступно: ещё не открыто либо последняя неудача. */
    private volatile String unavailable;
    /** Первая попытка открытия закончилась (успехом или отказом). */
    private final CountDownLatch firstAttempt = new CountDownLatch(1);
    private final List<Runnable> readyListeners = new CopyOnWriteArrayList<>();
    private final Object openingLock = new Object();
    private volatile boolean closed;
    private volatile Thread opener;

    /** Готовое хранилище на одном пуле; для встроенной базы включает выбрасывание соединений после транзакций. */
    public static AuditStore open(HikariDataSource pool) {
        return open(pool, pool, AuditJournalDefaults.Store.READ_TIMEOUT_MILLIS);
    }

    /** Готовое хранилище с раздельными пулами записи и чтения; читатель страниц ограничен {@code readTimeoutMillis}. */
    public static AuditStore open(HikariDataSource writes, HikariDataSource reads, long readTimeoutMillis) {
        return new AuditStore(writes, reads, null, readTimeoutMillis);
    }

    /**
     * То же с ролью очистки: {@code purge} — пул учётной записи, которой дано удалять строки журнала.
     * На нём идут удаление порции и прочая фоновая работа (аренда, подсчёт квоты); null — пулом чтения,
     * то есть ролью приложения, которой база может отказать.
     */
    public static AuditStore open(HikariDataSource writes, HikariDataSource reads, HikariDataSource purge,
                                  long readTimeoutMillis) {
        return new AuditStore(writes, reads, purge, readTimeoutMillis);
    }

    private AuditStore(HikariDataSource writes, HikariDataSource reads, HikariDataSource purge, long readTimeoutMillis) {
        this.pool = writes;
        this.readingPool = writes == reads ? null : reads;
        this.purgePool = purge;
        // встроенная база узнаётся по адресу, без соединения: открытие хранилища не ходит в базу
        boolean discard = embedded(writes) || embedded(reads) || embedded(purge);
        DiscardingDataSource source = new DiscardingDataSource(writes, discard, this::unavailableReason);
        this.dataSource = source;
        // один пул — один источник: чтение и запись видят одну и ту же обёртку соединений
        this.readingSource = writes == reads ? source : new DiscardingDataSource(reads, discard, this::unavailableReason);
        this.purgeTransactions = new JdbcTransactionManager(purgeSource(discard));
        this.jdbc = new JdbcTemplate(dataSource);
        this.reads = new JdbcTemplate(readingSource);
        this.reads.setQueryTimeout((int) Math.max(1, (readTimeoutMillis + 999) / 1_000));
        this.maintenance = new JdbcTemplate(purgeTransactions.getDataSource());
        this.transactions = new JdbcTransactionManager(dataSource);
        this.transaction = new TransactionTemplate(transactions);
        this.maintenanceTransaction = new TransactionTemplate(purgeTransactions);
    }

    /** Соединения фоновой работы: роль очистки, когда она задана, иначе — пул чтения. */
    private DataSource purgeSource(boolean discard) {
        return purgePool == null ? readingSource : new DiscardingDataSource(purgePool, discard, this::unavailableReason);
    }

    /** Задана ли роль очистки: без неё удаление строк идёт ролью приложения. */
    public boolean purgesWithMaintenanceRole() {
        return purgePool != null;
    }

    private static boolean embedded(HikariDataSource pool) {
        return pool != null && pool.getJdbcUrl() != null
                && pool.getJdbcUrl().toLowerCase(Locale.ROOT).startsWith(EMBEDDED_URL);
    }

    /**
     * Задаёт открытие хранилища — соединение, миграцию и проверку схемы — и делает его недоступным,
     * пока процедура не пройдёт. Процедура обращается к базе только через {@link #pool()}: источники
     * хранилища до открытия закрыты.
     */
    public AuditStore opening(Runnable opening) {
        synchronized (openingLock) {
            this.opening = opening;
            this.unavailable = opening == null ? null : NOT_OPENED;
            if (opening == null) {
                firstAttempt.countDown();
            }
        }
        return this;
    }

    /** Хранилище открыто: соединения доступны. */
    public boolean isReady() {
        return unavailable == null;
    }

    /** Почему хранилище недоступно; null — оно открыто. */
    public String unavailableReason() {
        return unavailable;
    }

    /** Дожидается исхода первой попытки открытия — не дольше {@code timeout}; true — хранилище открыто. */
    public boolean awaitOpened(Duration timeout) {
        if (opening != null) {
            try {
                firstAttempt.await(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return unavailable == null;
    }

    /** Хранилище откроется (или уже открыто): ждущие записи уходят в него, не дожидаясь паузы повтора. */
    public void onReady(Runnable listener) {
        synchronized (openingLock) {
            if (unavailable != null) {
                readyListeners.add(listener);
                return;
            }
        }
        listener.run();
    }

    /** Открывает хранилище в фоновой нити с повторами: запуск приложения не ждёт базы журнала. */
    public void start() {
        if (opening == null) {
            return;
        }
        opener = new Thread(this::openUntilReady, "user-activity-store-opener");
        opener.setDaemon(true);
        opener.start();
    }

    /** Повторяет открытие, пока база журнала не вернётся; причина отказа пишется, когда меняется. */
    private void openUntilReady() {
        String reported = null;
        while (!closed) {
            try {
                openNow();
                return;
            } catch (IllegalStateException failure) {
                if (!closed && !failure.getMessage().equals(reported)) {
                    reported = failure.getMessage();
                    log.error("user_activity_store_unavailable reason={} retry_seconds={}"
                            + " hint=the application keeps running: journal reads answer 503 and writes wait in the journal queue",
                            failure.getMessage(), AuditJournalDefaults.Store.OPEN_RETRY_MILLIS / 1_000);
                }
            }
            try {
                Thread.sleep(AuditJournalDefaults.Store.OPEN_RETRY_MILLIS);
            } catch (InterruptedException stopped) {
                return;
            }
        }
    }

    /**
     * Одна попытка открытия в нити вызывающего (нити открытия, тестов). Неудача оставляет хранилище
     * недоступным с названной причиной и бросает её; успех открывает соединения и будит ждущих.
     */
    public void openNow() {
        Runnable procedure = opening;
        if (procedure == null || closed) {
            return;
        }
        synchronized (openingLock) {
            if (unavailable == null || closed) {
                return;
            }
            try {
                procedure.run();
            } catch (RuntimeException failure) {
                unavailable = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                throw failure;
            } finally {
                firstAttempt.countDown();
            }
            unavailable = null;
            readyListeners.forEach(listener -> {
                try {
                    listener.run();
                } catch (RuntimeException listenerFailure) {
                    log.warn("user_activity_store_ready_listener_failed", listenerFailure);
                }
            });
            readyListeners.clear();
        }
    }

    /** Источник соединений записи: закрыт, пока хранилище не открыто. */
    public DataSource dataSource() {
        return dataSource;
    }

    /** Пул записи без промежуточного источника: его настройками и закрывает владелец хранилища. */
    public HikariDataSource pool() {
        return pool;
    }

    /** Пул чтения и фоновой работы; он же пул записи, когда пул один. */
    public HikariDataSource readingPool() {
        return readingPool == null ? pool : readingPool;
    }

    /** Пул роли очистки без промежуточного источника; null — роль не задана, фоновая работа идёт пулом чтения. */
    public HikariDataSource purgePool() {
        return purgePool;
    }

    /** Соединения записи: батчи событий и голова цепочки. */
    public JdbcTemplate jdbc() {
        return jdbc;
    }

    /** Транзакции записи адаптеров журнала. */
    public PlatformTransactionManager transactions() {
        return transactions;
    }

    /** Чтение страниц, поиска и подсчётов: запрос обрывается по пределу читателя. */
    public JdbcTemplate reads() {
        return reads;
    }

    /** Фоновая работа — очистка, аренда: долгие агрегаты и удаление порции. */
    public JdbcTemplate maintenance() {
        return maintenance;
    }

    /** Менеджер транзакций фоновой работы: порция очистки и её отметки цепочки — одна его транзакция. */
    public PlatformTransactionManager maintenanceTransactionManager() {
        return purgeTransactions;
    }

    /** Транзакции фоновой работы на том же порту, что и запись. */
    public UserActivityStoreTransactions maintenanceTransactions() {
        return maintenanceTransactions;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return transaction.execute(status -> work.get());
    }

    @Override
    public void close() {
        closed = true;
        Thread thread = opener;
        if (thread != null) {
            thread.interrupt();
        }
        try {
            pool.close();
        } finally {
            try {
                if (purgePool != null) {
                    purgePool.close();
                }
            } finally {
                if (readingPool != null) {
                    readingPool.close();
                }
            }
        }
    }
}

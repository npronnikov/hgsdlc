package ru.hgd.sdlc.application.useractivity.service;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRowHash;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Настоящий писатель и настоящий адаптер записи на настоящем PostgreSQL: событие, которое база
 * отвергает ограничением таблицы, не встаёт навсегда в голову очереди — остальные записываются,
 * а оно уходит в карантин и называется в отчёте о доставке.
 */
@Testcontainers(disabledWithoutDocker = true)
class UserActivityWriterPostgresTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void eventRejectedByTheDatabaseIsQuarantinedWhileTheRestOfItsBatchIsWritten() throws Exception {
        DataSource dataSource = dataSource();
        migrate(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        // тесты класса делят один контейнер: журнал начинается с чистого листа
        emptyJournal(jdbc);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        JdbcUserActivityChain chain = new JdbcUserActivityChain(jdbc, transactions, new UserActivityRowHash("pg-key", List.of()));
        JdbcUserActivityStore store = new JdbcUserActivityStore(jdbc, transactions, chain);
        // база отвергает одно событие детерминированно — нарушением ограничения таблицы (SQLState 23514)
        jdbc.execute("ALTER TABLE user_activity_events ADD CONSTRAINT c1_writer_no_mallory CHECK (user_id <> 'mallory')");
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter writer = new UserActivityWriter(store, 100, 500, executor, 10, 500, null);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        List<UUID> ids = new ArrayList<>();
        try {
            // одним батчем: нить записи занята, пока все шесть не накопятся
            CountDownLatch release = blockWriterThread(executor);
            for (int i = 0; i < 6; i++) {
                UUID id = UUID.randomUUID();
                ids.add(id);
                writer.enqueue(event(id, i == 3 ? "mallory" : "user-" + i));
            }
            release.countDown();

            await(() -> !reports.isEmpty() && writer.pendingCount() == 0);
            UserActivityWriter.DeliveryReport report = reports.get(0);
            assertThat(report.lostEvents()).isEqualTo(1);
            assertThat(report.quarantinedEvents()).containsExactly(ids.get(3));
            assertThat(report.delayedEvents()).isEqualTo(5);
            assertThat(report.lastError()).contains("c1_writer_no_mallory");
            // пять записаны одной цепочкой, отвергнутого в таблице нет, голова подписана и называет последнюю
            assertThat(jdbc.queryForList("SELECT user_id FROM user_activity_events ORDER BY seq", String.class))
                    .containsExactly("user-0", "user-1", "user-2", "user-4", "user-5");
            UserActivityIntegrityReport integrity = chain.verify();
            assertThat(integrity.intact()).as(integrity.toString()).isTrue();
            assertThat(integrity.verifiedRows()).isEqualTo(5);
            assertThat(writer.lostCount()).isEqualTo(1);
            assertThat(writer.deliveryFailing()).isFalse();
        } finally {
            writer.shutdown();
            executor.shutdownNow();
            jdbc.execute("ALTER TABLE user_activity_events DROP CONSTRAINT c1_writer_no_mallory");
        }
    }

    /** Недоступное хранилище — не «яд»: ничего не отбраковывается, всё ждёт и дописывается с восстановлением. */
    @Test
    void unavailableStoreIsWaitedForAndNothingIsQuarantined() throws Exception {
        DataSource dataSource = dataSource();
        migrate(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        emptyJournal(jdbc);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        JdbcUserActivityChain chain = new JdbcUserActivityChain(jdbc, transactions, new UserActivityRowHash("pg-key", List.of()));
        AtomicInteger attempts = new AtomicInteger();
        UserActivityEventSink store = events -> {
            attempts.incrementAndGet();
            new JdbcUserActivityStore(jdbc, transactions, chain).append(events);
        };
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        UserActivityWriter writer = new UserActivityWriter(store, 100, 500, executor, 10, 500, null);
        List<UserActivityWriter.DeliveryReport> reports = new CopyOnWriteArrayList<>();
        writer.addDeliveryListener(reports::add);
        jdbc.execute("ALTER TABLE user_activity_events RENAME TO user_activity_events_away");
        try {
            CountDownLatch release = blockWriterThread(executor);
            for (int i = 0; i < 3; i++) {
                writer.enqueue(event(UUID.randomUUID(), "user-" + i));
            }
            release.countDown();
            // не менее трёх заходов: деление успело бы дойти до одиночных событий, отвергай база по содержимому
            await(() -> attempts.get() >= 3);
            Thread.sleep(300);

            assertThat(reports).isEmpty();
            assertThat(writer.lostCount()).isZero();
            assertThat(writer.pendingCount()).isEqualTo(3);
            assertThat(writer.deliveryFailing()).isTrue();
            assertThat(writer.failedCount()).isEqualTo(3);

            jdbc.execute("ALTER TABLE user_activity_events_away RENAME TO user_activity_events");

            await(() -> !reports.isEmpty() && writer.pendingCount() == 0);
            UserActivityWriter.DeliveryReport report = reports.get(0);
            assertThat(report.lostEvents()).isZero();
            assertThat(report.quarantinedEvents()).isEmpty();
            assertThat(report.delayedEvents()).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class)).isEqualTo(3L);
        } finally {
            writer.shutdown();
            executor.shutdownNow();
            // внутри try таблица уже возвращена на место — второй раз переименовывать нечего
            if (Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT to_regclass('public.user_activity_events_away') IS NOT NULL", Boolean.class))) {
                jdbc.execute("ALTER TABLE user_activity_events_away RENAME TO user_activity_events");
            }
        }
    }

    private static void emptyJournal(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM user_activity_events");
        jdbc.update("DELETE FROM user_activity_chain_gaps");
        jdbc.update("UPDATE user_activity_chain_head SET last_hash = NULL, last_seq = NULL, verified_seq = NULL, "
                + "head_hash = NULL WHERE id = 1");
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void migrate(DataSource dataSource) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, database).update(new Contexts());
        }
    }

    /** Занимает единственную нить писателя до отпирания защёлки: накопленное уйдёт одним батчем. */
    private static CountDownLatch blockWriterThread(ScheduledExecutorService executor) throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        executor.execute(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        return release;
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !condition.getAsBoolean()) {
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).as("condition within 10 seconds").isTrue();
    }

    private static UserActivityEventEntity event(UUID id, String userId) {
        return UserActivityEventEntity.builder()
                .id(id)
                .occurredAt(Instant.now())
                .userId(userId)
                .usernameSnapshot(userId)
                .eventType(UserActivityType.USER_MUTATION)
                .action("test.action")
                .result(ActivityResult.SUCCESS)
                .build();
    }
}

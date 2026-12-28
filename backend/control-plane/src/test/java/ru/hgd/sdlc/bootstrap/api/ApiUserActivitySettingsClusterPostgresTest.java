package ru.hgd.sdlc.bootstrap.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.eventstream.PostgresNotificationReceiver;

import java.sql.DriverManager;
import java.time.Duration;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Настройки журнала между двумя экземплярами Control Plane на настоящем PostgreSQL. Категория assistant —
 * она одна не обязательна по умолчанию, поэтому её включение можно менять.
 */
@Testcontainers(disabledWithoutDocker = true)
class ApiUserActivitySettingsClusterPostgresTest {
    /** Как часто экземпляр сверяет настройки с базой: уведомление и переподписка должны обогнать сверку. */
    private static final Duration RECONCILE_INTERVAL = Duration.ofSeconds(30);

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void committedChangeReachesTheOtherInstanceRolledBackDoesNotAndResubscriptionReloads() throws Exception {
        try (var first = instance("cluster_first_admin"); var second = instance("cluster_second_admin")) {
            var settings = first.getBean(UserActivitySettingsService.class);
            var own = first.getBean(UserActivitySettingsCache.class);
            var other = second.getBean(UserActivitySettingsCache.class);
            var firstReceiver = first.getBean(PostgresNotificationReceiver.class);
            var secondReceiver = second.getBean(PostgresNotificationReceiver.class);
            var transactions = new TransactionTemplate(first.getBean(PlatformTransactionManager.class));

            // прогрев: оба экземпляра прочитали настройки до первого запроса
            assertThat(own.isEnabled(ActivityCategory.ASSISTANT)).isTrue();
            assertThat(other.isEnabled(ActivityCategory.ASSISTANT)).isTrue();

            // COMMIT: свой экземпляр — до возвращения из запроса, другой — по уведомлению, не дожидаясь сверки
            settings.update("assistant", false, null, "admin");
            assertThat(own.isEnabled(ActivityCategory.ASSISTANT)).isFalse();
            await().atMost(Duration.ofSeconds(5)).until(() -> !other.isEnabled(ActivityCategory.ASSISTANT));

            // ROLLBACK: ни строки в базе, ни уведомления — обе копии как были
            transactions.executeWithoutResult(status -> {
                settings.update("assistant", true, null, "admin");
                status.setRollbackOnly();
            });
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> !own.isEnabled(ActivityCategory.ASSISTANT) && !other.isEnabled(ActivityCategory.ASSISTANT));

            // разрыв подписки и правка напрямую в базе, без уведомления: перечитать её успеют только заново
            // подписавшиеся — задолго до сверки
            long firstConnections = firstReceiver.diagnostics().connections();
            long secondConnections = secondReceiver.diagnostics().connections();
            try (var admin = DriverManager.getConnection(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
                 var statement = admin.createStatement()) {
                statement.execute("""
                        WITH cut AS (SELECT pg_terminate_backend(pid) FROM pg_stat_activity
                            WHERE application_name = 'hgsdlc-event-listener' AND datname = current_database())
                        UPDATE system_settings SET setting_value = 'true'
                        WHERE setting_key = 'audit.user_activity.events.assistant.enabled' AND (SELECT count(*) FROM cut) > 0
                        """);
            }
            await().atMost(RECONCILE_INTERVAL.minusSeconds(5))
                    .until(() -> own.isEnabled(ActivityCategory.ASSISTANT) && other.isEnabled(ActivityCategory.ASSISTANT));
            assertThat(firstReceiver.diagnostics().connections()).isGreaterThan(firstConnections);
            assertThat(secondReceiver.diagnostics().connections()).isGreaterThan(secondConnections);
        }
    }

    /** Экземпляр Control Plane в той сборке, в какой он работает на PostgreSQL. */
    private static ServletWebServerApplicationContext instance(String admin) {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--spring.profiles.active=prod,postgres",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--server.address=127.0.0.1",
                "--app.version=99.1.0",
                "--server.port=0",
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--hgsdlc.worker.execution-profile-key=role-test",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=" + admin,
                "--auth.seed-users[0].display-name=Cluster settings test",
                "--auth.seed-users[0].password=cluster-settings-password",
                "--auth.seed-users[0].global-role=ADMIN");
        return (ServletWebServerApplicationContext) application.getApplicationContext();
    }
}

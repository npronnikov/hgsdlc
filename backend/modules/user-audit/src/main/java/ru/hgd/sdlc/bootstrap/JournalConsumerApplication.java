package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;

/**
 * Отдельный процесс читателя журнала действий: без входящего API читает топик, проверяет схему записи
 * и кладёт события в базу журнала; запись неверной схемы уходит в карантин. Собирается задачей
 * {@code :modules:user-audit:journalConsumerJar} в {@code hgsdlc-journal-consumer.jar}.
 */
@SpringBootConfiguration
@EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, KafkaAutoConfiguration.class})
@EnableConfigurationProperties({AuditUserActivityProperties.class, DataSourceProperties.class})
@Import({AuditStoreConfiguration.class, UserActivityKafkaConsumerConfig.class})
public class JournalConsumerApplication {

    /** Мосты к переменным поставки базы журнала — те же, что в application.yml площадки (user-audit.store.*). */
    public static final String[] STORE_BRIDGES = {
            "user-audit.store.url=${USER_AUDIT_DB_URL:}",
            "user-audit.store.username=${USER_AUDIT_DB_USERNAME:}",
            "user-audit.store.password=${USER_AUDIT_DB_PASSWORD:}",
            "user-audit.store.driver-class-name=${USER_AUDIT_DB_DRIVER_CLASS_NAME:}"};

    public static void main(String[] args) {
        new SpringApplicationBuilder(JournalConsumerApplication.class)
                .web(WebApplicationType.NONE)
                // Kafka читателя — те же ключи user-audit.kafka.* (UserAuditKafka), что у площадки
                .properties(STORE_BRIDGES)
                .properties("spring.datasource.url=${DB_URL:}",
                        "spring.datasource.username=${DB_USERNAME:hgsdlc}",
                        "spring.datasource.password=${DB_PASSWORD:}")
                .run(args);
    }
}

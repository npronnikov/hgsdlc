package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.List;

/**
 * Настройки Kafka журнала: стандартные ключи Spring Kafka под префиксом {@code user-audit.kafka}
 * ({@code bootstrap-servers}, {@code consumer.*}, {@code producer.*}, {@code security.*}, {@code ssl.*},
 * {@code listener.*}) уходят клиенту целиком, без перекладки ключей в коде; имена переменных окружения
 * Spring Boot выводит из ключа сам ({@code USER_AUDIT_KAFKA_CONSUMER_GROUP_ID}); имя топика —
 * единственный собственный ключ журнала ({@code user-audit.kafka.topic}).
 *
 * <p>Если {@code user-audit.kafka.bootstrap-servers} не задан или пуст, берётся
 * {@code spring.kafka.bootstrap-servers} (переменная {@code SPRING_KAFKA_BOOTSTRAP_SERVERS}) —
 * существующие поставки работают без изменений.
 */
public final class UserAuditKafka {

    /** Префикс блока Kafka журнала. */
    public static final String PREFIX = "user-audit.kafka";

    private static final Bindable<KafkaProperties> TARGET = Bindable.of(KafkaProperties.class);
    private static final Bindable<List<String>> SERVERS = Bindable.listOf(String.class);

    private UserAuditKafka() {
    }

    /** Настройки Spring Kafka журнала из {@value #PREFIX} с запасным адресом кластера платформы. */
    public static KafkaProperties properties(ConfigurableEnvironment environment) {
        Binder binder = Binder.get(environment);
        KafkaProperties properties = binder.bindOrCreate(PREFIX, TARGET);
        List<String> servers = binder.bind(PREFIX + ".bootstrap-servers", SERVERS).orElse(List.of());
        properties.setBootstrapServers(servers.isEmpty()
                ? binder.bind("spring.kafka.bootstrap-servers", SERVERS).orElse(new KafkaProperties().getBootstrapServers())
                : servers);
        return properties;
    }
}

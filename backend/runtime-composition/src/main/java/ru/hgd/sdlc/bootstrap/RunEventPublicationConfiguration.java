package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.adapters.persistence.events.PostgresTransactionalNotifications;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;

/** Writer-only composition, required in API, Worker and Standalone. */
@Configuration(proxyBeanMethods = false)
@Import(RunChangePersistenceConfiguration.class)
public class RunEventPublicationConfiguration {
    @Bean
    RunEventPublisher runEventPublisher(JdbcTemplate jdbc, Environment environment, ObjectMapper mapper,
            ApplicationEventPublisher localEvents) {
        if (EventPublicationTopology.splitPostgres(jdbc, environment)) {
            var postgres = new PostgresTransactionalNotifications(jdbc, mapper);
            return event -> postgres.publish(RunChangedEvent.CHANNEL, event);
        }
        return event -> {
            if (!TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new IllegalStateException("Run event publication requires the writer transaction");
            }
            localEvents.publishEvent(event);
        };
    }
}

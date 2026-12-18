package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.hibernate.jpa.boot.spi.IntegratorProvider;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.adapters.persistence.events.PostgresTransactionalNotifications;
import ru.hgd.sdlc.adapters.persistence.execution.events.HibernateRunChanges;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadRevisions;
import ru.hgd.sdlc.adapters.persistence.execution.events.TransactionalRunChanges;
import ru.hgd.sdlc.application.execution.event.RunChangedEvent;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;

import java.util.List;

/** Writer-only composition, required in API, Worker and Standalone. */
@Configuration(proxyBeanMethods = false)
public class RunEventPublicationConfiguration {
    @Bean
    @DependsOnDatabaseInitialization
    RunReadRevisions runReadRevisions(JdbcTemplate jdbc) {
        // A newly deployed Worker must wait for the API migration and the new table grant.
        jdbc.query("SELECT run_id FROM run_read_revisions WHERE 1 = 0", rs -> { });
        return new RunReadRevisions(jdbc, RuntimePersistenceDialect.from(jdbc));
    }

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

    @Bean
    TransactionalRunChanges transactionalRunChanges(RunReadRevisions revisions, RunEventPublisher publisher) {
        return new TransactionalRunChanges(revisions, publisher);
    }

    @Bean
    HibernatePropertiesCustomizer runChangesIntegrator(TransactionalRunChanges changes) {
        return props -> props.put("hibernate.integrator_provider",
                (IntegratorProvider) () -> List.of(new HibernateRunChanges(changes)));
    }
}

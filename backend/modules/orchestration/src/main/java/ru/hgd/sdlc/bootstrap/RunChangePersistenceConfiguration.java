package ru.hgd.sdlc.bootstrap;

import org.hibernate.jpa.boot.spi.IntegratorProvider;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.adapters.persistence.execution.events.HibernateRunChanges;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadRevisions;
import ru.hgd.sdlc.adapters.persistence.execution.events.TransactionalRunChanges;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.port.in.RunOutboundRecordChanges;

import java.util.List;

@Configuration(proxyBeanMethods = false)
public class RunChangePersistenceConfiguration {
    @Bean
    @DependsOnDatabaseInitialization
    RunReadRevisions runReadRevisions(JdbcTemplate jdbc) {
        // A newly deployed Worker must wait for the API migration and its table grant.
        jdbc.query("SELECT read_state_json FROM run_read_revisions WHERE 1 = 0", rs -> { });
        return new RunReadRevisions(jdbc, RuntimePersistenceDialect.from(jdbc));
    }

    @Bean
    TransactionalRunChanges transactionalRunChanges(RunReadRevisions revisions, RunEventPublisher publisher) {
        return new TransactionalRunChanges(revisions, publisher);
    }

    @Bean
    RunOutboundRecordChanges runOutboundRecordChanges(TransactionalRunChanges changes) {
        return ids -> ids.forEach(id -> changes.record(id, RunReadSection.OUTBOUND_HOOKS));
    }

    @Bean
    HibernatePropertiesCustomizer runChangesIntegrator(TransactionalRunChanges changes) {
        return props -> props.put("hibernate.integrator_provider",
                (IntegratorProvider) () -> List.of(new HibernateRunChanges(changes)));
    }
}

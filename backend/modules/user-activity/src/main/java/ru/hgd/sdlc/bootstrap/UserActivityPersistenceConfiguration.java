package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityJobLease;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityJpaRepository;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.bootstrap.useractivity.JournalingExecutionAuditEventRepository;
import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;

@Configuration(proxyBeanMethods = false)
public class UserActivityPersistenceConfiguration {

    /** Аренда фоновой работы журнала: очистка и проверка целостности идут на одном экземпляре за раз. */
    @Bean
    public UserActivityJobLease userActivityJobLease(JdbcTemplate jdbcTemplate,
                                                     ObjectProvider<AuditUserActivityProperties> auditProperties) {
        return new JdbcUserActivityJobLease(jdbcTemplate,
                auditProperties.getIfAvailable(AuditUserActivityProperties::new).getSourceNode());
    }

    @Bean
    public UserActivityRepository userActivityRepository(UserActivityJpaRepository userActivityJpaRepository,
                                                         ObjectProvider<JdbcUserActivityChain> chain) {
        return new UserActivityRepositoryImpl(userActivityJpaRepository, chain.getIfAvailable());
    }

    /**
     * Хранилище аудита запусков с мостом в журнал действий: системные события (жизненный цикл
     * запуска, гейты, агент, публикация) проходят через одну точку — {@code save}. Само
     * JPA-хранилище остаётся отдельным бином, чтобы не потерять его транзакционность.
     */
    @Bean
    @Primary
    public ExecutionAuditEventRepository journalingExecutionAuditEventRepository(
            @Qualifier("executionAuditEventRepository") ExecutionAuditEventRepository auditEventRepository,
            ObjectProvider<RunAuditJournalBridge> runAuditJournalBridge
    ) {
        RunAuditJournalBridge bridge = runAuditJournalBridge.getIfAvailable();
        return bridge == null
                ? auditEventRepository
                : new JournalingExecutionAuditEventRepository(auditEventRepository, bridge);
    }
}

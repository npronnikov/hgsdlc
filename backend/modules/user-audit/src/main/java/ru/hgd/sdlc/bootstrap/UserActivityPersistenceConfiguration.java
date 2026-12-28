package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Qualifier;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityJobLease;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityRepository;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityJobLease;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;

@Configuration(proxyBeanMethods = false)
public class UserActivityPersistenceConfiguration {

    /**
     * Транзакции фоновой работы журнала (очистка) — на отдельном пуле чтения с долгим пределом.
     * Не {@code @Primary}: внедрение по типу без уточнения даёт транзакции записи (сам бин
     * хранилища), а очистка получает эти по имени.
     */
    @Bean(UserActivityStoreTransactions.MAINTENANCE)
    public UserActivityStoreTransactions userActivityMaintenanceTransactions(AuditStore auditStore) {
        return auditStore.maintenanceTransactions();
    }

    /** Аренда фоновой работы журнала: очистка идёт на одном экземпляре за раз. */
    @Bean
    public UserActivityJobLease userActivityJobLease(AuditStore auditStore,
                                                     ObjectProvider<AuditUserActivityProperties> auditProperties) {
        return new JdbcUserActivityJobLease(auditStore.maintenance(),
                auditProperties.getIfAvailable(AuditUserActivityProperties::new).getSourceNode());
    }

    /** Читатель ходит к базе соединениями читателя, очистка удаляет порцию соединениями фоновой работы. */
    @Bean
    public UserActivityRepository userActivityRepository(AuditStore auditStore,
                                                         @Qualifier(UserActivityStoreTransactions.MAINTENANCE)
                                                         UserActivityStoreTransactions maintenance) {
        return new JdbcUserActivityRepository(auditStore.reads(), auditStore.maintenance(), maintenance);
    }

    /**
     * Хранилище открылось (база журнала вернулась или прошла миграция): писатель повторяет ждущие события
     * сразу, не дожидаясь паузы повтора.
     */
    @Bean
    public SmartInitializingSingleton journalStoreWakesTheWriter(AuditStore auditStore,
                                                                 ObjectProvider<UserActivityWriter> writer) {
        UserActivityWriter journal = writer.getIfAvailable();
        return journal == null ? () -> { } : () -> auditStore.onReady(journal::storeAvailable);
    }
}

package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotOperationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;

@Configuration
public class PersistenceAdaptersConfig {
    @Bean
    public FailureSnapshotRepository failureSnapshotRepository(
            FailureSnapshotOperationJpaRepository repository,
            PlatformTransactionManager transactionManager
    ) {
        return new FailureSnapshotRepositoryImpl(repository, transactionManager);
    }
}

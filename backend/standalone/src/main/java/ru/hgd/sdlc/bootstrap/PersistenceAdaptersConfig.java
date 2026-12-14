package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotOperationJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.FailureSnapshotRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;

@Configuration
public class PersistenceAdaptersConfig {
    @Bean
    public ProjectPublicationTemplatesRepository projectPublicationTemplatesRepository(
            ProjectPublicationTemplatesJpaRepository repository
    ) {
        return new ProjectPublicationTemplatesRepositoryImpl(repository);
    }

    @Bean
    public FailureSnapshotRepository failureSnapshotRepository(
            FailureSnapshotOperationJpaRepository repository,
            PlatformTransactionManager transactionManager
    ) {
        return new FailureSnapshotRepositoryImpl(repository, transactionManager);
    }
}

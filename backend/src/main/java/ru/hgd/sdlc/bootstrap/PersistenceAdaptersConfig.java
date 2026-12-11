package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.*;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigRepositoryImpl;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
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

    @Bean
    public GateReviewCycleRepository gateReviewCycleRepository(
            GateReviewCycleJpaRepository repository
    ) {
        return new GateReviewCycleRepositoryImpl(repository);
    }

    @Bean
    public GateReviewSlotRepository gateReviewSlotRepository(
            GateReviewSlotJpaRepository repository
    ) {
        return new GateReviewSlotRepositoryImpl(repository);
    }

    @Bean
    public GateReviewCommentRepository gateReviewCommentRepository(
            GateReviewCommentJpaRepository repository,
            ru.hgd.sdlc.adapters.persistence.execution.GateReviewReplyJpaRepository replies
    ) {
        return new GateReviewCommentRepositoryImpl(repository, replies);
    }
}

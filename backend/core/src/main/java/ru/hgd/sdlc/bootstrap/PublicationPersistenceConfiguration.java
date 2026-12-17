package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.CatalogPublicationStateStoreImpl;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationApprovalJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationJobJpaRepository;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.publication.PublicationRequestJpaRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;

@Configuration(proxyBeanMethods = false)
public class PublicationPersistenceConfiguration {
    @Bean
    public CatalogPublicationStateStore catalogPublicationStateStore(NamedParameterJdbcTemplate jdbc) {
        return new CatalogPublicationStateStoreImpl(jdbc);
    }

    @Bean
    public PublicationRepository publicationRepository(
            PublicationRequestJpaRepository publicationRequestRepository,
            PublicationApprovalJpaRepository publicationApprovalRepository,
            PublicationJobJpaRepository publicationJobRepository
    ) {
        return new PublicationRepositoryImpl(
                publicationRequestRepository,
                publicationApprovalRepository,
                publicationJobRepository
        );
    }
}

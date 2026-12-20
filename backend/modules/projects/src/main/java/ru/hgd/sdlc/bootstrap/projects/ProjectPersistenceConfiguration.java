package ru.hgd.sdlc.bootstrap.projects;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.project.ProjectAuthorization;
import ru.hgd.sdlc.adapters.persistence.project.ProjectJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectLaunchProfileJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectLaunchProfileRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectPublicationTemplatesRepositoryImpl;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;

@Configuration(proxyBeanMethods = false)
@Import(ProjectAuthorization.class)
public class ProjectPersistenceConfiguration {
    @Bean
    ProjectRepository projectRepository(ProjectJpaRepository repository, ApplicationEventPublisher events) {
        return new ProjectRepositoryImpl(repository, events);
    }

    @Bean
    ProjectRepositoryRefRepository projectRepositoryRefRepository(ProjectRepositoryRefJpaRepository repository) {
        return new ProjectRepositoryRefRepositoryImpl(repository);
    }

    @Bean
    ProjectLaunchProfileRepository projectLaunchProfileRepository(ProjectLaunchProfileJpaRepository repository) {
        return new ProjectLaunchProfileRepositoryImpl(repository);
    }

    @Bean
    ProjectPublicationTemplatesRepository projectPublicationTemplatesRepository(ProjectPublicationTemplatesJpaRepository repository) {
        return new ProjectPublicationTemplatesRepositoryImpl(repository);
    }
}

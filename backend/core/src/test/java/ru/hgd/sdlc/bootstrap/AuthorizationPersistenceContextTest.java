package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = AuthorizationPersistenceContextTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:core_authorization;MODE=PostgreSQL",
                "spring.datasource.username=sa",
                "spring.jpa.hibernate.ddl-auto=validate"
        })
class AuthorizationPersistenceContextTest {
    @Autowired
    private ApplicationContext context;

    @Test
    void coreRegistersPolicyRepositories() {
        assertThat(context.getBeansOfType(ProjectRepository.class)).containsOnlyKeys("projectRepository");
        assertThat(context.getBeansOfType(TeamRepository.class)).containsOnlyKeys("teamRepository");
        // JPA-хранилище аудита — отдельный бин (транзакционность), порт поверх него — с мостом в журнал действий
        assertThat(context.getBeansOfType(ExecutionAuditEventRepository.class))
                .containsOnlyKeys("executionAuditEventRepository", "auditEventRepository");
        assertThat(context.getBean(ExecutionAuditEventRepository.class))
                .isSameAs(context.getBean("executionAuditEventRepository"));
        assertThat(context.getBeansOfType(ExecutionGateInstanceRepository.class)).containsOnlyKeys("executionGateInstanceRepository");
        assertThat(context.getBeansOfType(ExecutionRunRepository.class)).containsOnlyKeys("executionRunRepository");
        assertThat(context.getBeansOfType(ExecutionRunScheduleRepository.class)).containsOnlyKeys("executionRunScheduleRepository");
    }

    @Test
    void coreAuthorizesProjectReadsWithThePersistedTeamScope() {
        var projects = context.getBean(ProjectRepository.class);
        var authorization = context.getBean(AuthorizeUseCase.class);
        var now = Instant.now();
        var project = projects.save(Project.builder()
                .id(UUID.randomUUID())
                .name("Shared project")
                .teamId(Project.DEFAULT_TEAM_ID)
                .status(ProjectStatus.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build());
        var member = User.builder().enabled(true).teamRole(TeamRole.TEAM_MEMBER)
                .teamId(Project.DEFAULT_TEAM_ID).build();
        var otherTeamMember = User.builder().enabled(true).teamRole(TeamRole.TEAM_MEMBER)
                .teamId(UUID.randomUUID()).build();

        assertThat(authorization.requireProjectView(project.getId(), member).getId()).isEqualTo(project.getId());
        assertThatThrownBy(() -> authorization.requireProjectView(project.getId(), otherTeamMember))
                .isInstanceOf(NotFoundException.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({CorePersistenceConfiguration.class, AuthorizationService.class})
    static class TestApplication {
    }
}

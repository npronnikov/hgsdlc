package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePreflightService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Preflight внешних гейтов авторизован как model-preflight: без project_id —
 * отказ, чужой проект — 403 до каких-либо чтений, список адаптеров команды
 * видят только те, кто вправе запускать раны проекта.
 */
class ExternalGatePreflightAuthorizationTest {

    private WorkflowRepository workflowRepository;
    private AuthorizationService authorizationService;
    private ExternalGatePreflightService service;
    private final User user = Mockito.mock(User.class);
    private final UUID projectId = UUID.randomUUID();
    private ru.hgd.sdlc.domain.project.Project project;

    @BeforeEach
    void setUp() {
        workflowRepository = mock(WorkflowRepository.class);
        authorizationService = mock(AuthorizationService.class);
        project = mock(ru.hgd.sdlc.domain.project.Project.class);
        org.mockito.Mockito.lenient().when(project.getStatus())
                .thenReturn(ru.hgd.sdlc.domain.project.ProjectStatus.ACTIVE);
        org.mockito.Mockito.lenient().when(authorizationService.requireLaunchFromRunConsole(projectId, user))
                .thenReturn(project);
        service = new ExternalGatePreflightService(
                workflowRepository,
                new StaticListableBeanFactory().getBeanProvider(LegacyRunPreparation.class),
                mock(FlowYamlParser.class),
                mock(ExternalAdapterConfigRepository.class),
                authorizationService,
                mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService.class)
        );
    }

    @Test
    void projectIdIsRequired() {
        assertThatThrownBy(() -> service.preflight("f@0.1", null, user))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("project_id is required");
        verify(authorizationService, never()).requireLaunchFromRunConsole(any(), any());
    }

    @Test
    void launchAuthorizationIsEnforcedBeforeAnyLookup() {
        Mockito.doThrow(new ForbiddenException("PRODUCT_OWNER cannot launch from run console"))
                .when(authorizationService).requireLaunchFromRunConsole(projectId, user);

        assertThatThrownBy(() -> service.preflight("f@0.1", projectId, user))
                .isInstanceOf(ForbiddenException.class);

        verify(authorizationService).requireLaunchFromRunConsole(projectId, user);
        // Ни флоу, ни адаптеры не читаются до авторизации
        verify(workflowRepository, never()).findFirstByCanonicalName(any());
    }

    @Test
    void unknownFlowStillRequiresAuthorizationFirst() {
        when(workflowRepository.findFirstByCanonicalName("f@0.1"))
                .thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> service.preflight("f@0.1", projectId, user))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Flow not found");
        verify(authorizationService).requireLaunchFromRunConsole(projectId, user);
    }

    @Test
    void archivedProjectIsRejectedBeforeFlowLookup() {
        when(project.getStatus()).thenReturn(ru.hgd.sdlc.domain.project.ProjectStatus.ARCHIVED);

        assertThatThrownBy(() -> service.preflight("f@0.1", projectId, user))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("archived");
        // адаптеры архивного проекта не раскрываются
        verify(workflowRepository, never()).findFirstByCanonicalName(any());
    }

    @Test
    void unpublishedFlowIsRejectedLikeModelPreflight() {
        ru.hgd.sdlc.domain.catalog.workflow.FlowVersion draft =
                mock(ru.hgd.sdlc.domain.catalog.workflow.FlowVersion.class);
        when(draft.getStatus()).thenReturn(ru.hgd.sdlc.domain.catalog.workflow.FlowStatus.DRAFT);
        when(workflowRepository.findFirstByCanonicalName("f@0.1"))
                .thenReturn(java.util.Optional.of(draft));

        assertThatThrownBy(() -> service.preflight("f@0.1", projectId, user))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("not published");
    }
}

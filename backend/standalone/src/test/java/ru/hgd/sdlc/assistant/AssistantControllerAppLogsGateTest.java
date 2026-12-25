package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantStreamController;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;

import ru.hgd.sdlc.application.assistant.port.in.AssistantModelCatalogQuery;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Гейт лог-артефактов в воркспейсе ассистента: контроллер обновляет срез лога и
 * закрытый скилл перед каждым user-turn (chat и chatStream) ТОЛЬКО под реальным
 * {@code AuthorizationService.canViewAppLogs} (ADMIN или FLOW_CONFIGURATOR). Член команды не
 * дергает refreshAdminArtifacts — иначе получит логи платформы через
 * ассистента. Контроллер собирается напрямую с mock-портом (без MockMvc):
 * проверяется wiring гейта, а не стриминг (его пинит стриминговый тест архива).
 */
class AssistantControllerAppLogsGateTest {

    private AssistantAcpPort port;
    private AssistantController controller;
    private AssistantStreamController streamController;
    private Authentication adminAuth;
    private Authentication configuratorAuth;
    private Authentication teamMemberAuth;

    @BeforeEach
    void setUp() {
        port = mock(AssistantAcpPort.class);
        AssistantChatService chatService = mock(AssistantChatService.class);
        AssistantStreamHandler streamHandler = mock(AssistantStreamHandler.class);
        // Реальный authz: гейт проверяется честно (canViewAppLogs = enabled + operator),
        // репозитории не участвуют в этой ветке.
        AuthorizationService authorizationService = new AuthorizationService(
                mock(ProjectRepository.class),
                mock(ExecutionRunRepository.class),
                mock(ExecutionAuditEventRepository.class),
                mock(ExecutionGateInstanceRepository.class),
                mock(ExecutionRunScheduleRepository.class),
                mock(TeamRepository.class),
                mock(ProjectAccess.class), org.mockito.Mockito.mock(ru.hgd.sdlc.application.authz.GateVisibility.class));
        var turns = new AssistantTurnExecution(port, chatService, streamHandler, authorizationService::canViewAppLogs,
                mock(ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantArtifacts.class));
        var owner = new AssistantConversationAccess.OwnerAddress(
                new AssistantConversationAccess.OwnerIdentity("assistant-worker", UUID.randomUUID()), null);
        var access = mock(AssistantConversationAccess.class);
        when(access.bind(any(), any(), any())).thenReturn(owner);
        when(access.ownerForModels(any(), any())).thenReturn(Optional.of(owner));
        controller = new AssistantController(port, chatService, Optional.of(turns), access, Optional.empty(),
                mock(AssistantModelCatalogQuery.class));
        streamController = new AssistantStreamController(access, Optional.empty(), Optional.of(turns), mock(AssistantNdjson.class));

        adminAuth = auth(user(GlobalRole.ADMIN));
        configuratorAuth = auth(user(GlobalRole.FLOW_CONFIGURATOR));
        teamMemberAuth = auth(User.builder().id(UUID.randomUUID()).username("team-member")
                .displayName("Team member").teamRole(TeamRole.TEAM_MEMBER)
                .teamId(UUID.randomUUID()).enabled(true).createdAt(Instant.now()).build());

        // resolveWarmth резолвит холодную сессию; пер-юзерный turn разрешён.
        when(port.acquire(anyString())).thenReturn(new TurnContext(mock(ContextDedup.class), true));
        when(port.tryAcquireUserTurn(anyString())).thenReturn(true);
    }

    @Test
    void chatTurnOfAdminRefreshesAdminArtifacts() {
        UUID conv = UUID.randomUUID();

        controller.chat(conv, context("ран упал без errorCode"), null, adminAuth);

        verify(port).refreshAdminArtifacts(conv.toString());
    }

    @Test
    void chatTurnOfConfiguratorRefreshesLogArtifacts() {
        UUID conv = UUID.randomUUID();

        controller.chat(conv, context("ран упал без errorCode"), null, configuratorAuth);

        verify(port).refreshAdminArtifacts(conv.toString());
    }

    @Test
    void chatTurnOfTeamMemberDoesNotRefreshLogArtifacts() {
        UUID conv = UUID.randomUUID();

        controller.chat(conv, context("ран упал без errorCode"), null, teamMemberAuth);

        verify(port, never()).refreshAdminArtifacts(anyString());
    }

    @Test
    void chatStreamTurnOfAdminRefreshesAdminArtifacts() throws Exception {
        UUID conv = UUID.randomUUID();

        StreamingResponseBody body = streamController
                .chatStream(conv, context("гейт не закрылся после CI", AssistantScreen.SETTINGS), null, adminAuth)
                .getBody();
        body.writeTo(new ByteArrayOutputStream());

        verify(port).refreshAdminArtifacts(conv.toString());
    }

    @Test
    void chatStreamTurnOfConfiguratorRefreshesLogArtifacts() throws Exception {
        UUID conv = UUID.randomUUID();

        StreamingResponseBody body = streamController
                .chatStream(conv, context("гейт не закрылся после CI", AssistantScreen.HUMAN_GATE), null, configuratorAuth)
                .getBody();
        body.writeTo(new ByteArrayOutputStream());

        verify(port).refreshAdminArtifacts(conv.toString());
    }

    // ---- helpers ----

    private static User user(GlobalRole role) {
        return User.builder()
                .id(UUID.randomUUID())
                .username(role.name().toLowerCase() + "-user")
                .displayName(role.name())
                .globalRole(role)
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private static Authentication auth(User principal) {
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(principal);
        return authentication;
    }

    private static ChatContext context(String message) {
        return new ChatContext(message, null, List.of());
    }

    private static ChatContext context(String message, AssistantScreen screen) {
        return new ChatContext(message, new ChatContext.UiContext(screen, null, null, null), List.of());
    }
}

package ru.hgd.sdlc.project;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.project.ProjectLaunchProfileController;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Контракт REST-слоя конфигураций запуска: null-поля (артефакт-репозиторий не
 * задан) не должны ронять сериализацию ответа — Map.entry запрещает null,
 * поэтому view собирается в LinkedHashMap (регрессия на NPE первого прогона).
 * Имя и флоу едут телом PUT, отдельная конфигурация читается по id.
 */
class ProjectLaunchProfileControllerTest {

    private static final UUID PROJECT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final ProjectLaunchProfileService service = mock(ProjectLaunchProfileService.class);
    private final ProjectLaunchProfileController controller = new ProjectLaunchProfileController(service);
    private final User actor = mock(User.class);

    private ProjectLaunchProfileService.ProfileView view(String repositoryAlias) {
        return new ProjectLaunchProfileService.ProfileView(
                UUID.randomUUID(), PROJECT_ID, "Trio Project", "Ночная сборка", "flow@1.0", repositoryAlias,
                "pr", "require_all_gates", Map.of(), "ok", "unset", List.of(),
                "tester", Instant.now(), Instant.now(), 0L, false, null);
    }

    @Test
    void nullRepositoryAliasDoesNotBreakListResponse() {
        when(service.listByProject(PROJECT_ID, actor)).thenReturn(List.of(view(null)));

        List<Map<String, Object>> response = controller.list(PROJECT_ID, actor);

        assertThat(response).hasSize(1);
        assertThat(response.get(0)).containsKey("flow_repository_alias");
        assertThat(response.get(0).get("flow_repository_alias")).isNull();
        assertThat(response.get(0)).containsEntry("name", "Ночная сборка");
        assertThat(response.get(0)).containsEntry("project_name", "Trio Project");
    }

    @Test
    void nullRepositoryAliasDoesNotBreakSingleAndUpsertResponses() {
        UUID profileId = UUID.randomUUID();
        when(service.get(PROJECT_ID, profileId, actor)).thenReturn(view(null));
        Map<String, Object> single = controller.get(PROJECT_ID, profileId, actor);
        assertThat(single.get("flow_repository_alias")).isNull();
        assertThat(single.get("name")).isEqualTo("Ночная сборка");

        when(service.upsert(eq(PROJECT_ID), any(), eq(actor))).thenReturn(view(null));
        ProjectLaunchProfileController.UpsertRequest request = new ProjectLaunchProfileController.UpsertRequest(
                "Ночная сборка", "flow@1.0", null, "pr", "require_all_gates", Map.of(), null);
        assertThatCode(() -> controller.upsert(PROJECT_ID, request, actor))
                .doesNotThrowAnyException();
        org.mockito.ArgumentCaptor<ProjectLaunchProfileService.UpsertCommand> captor =
                org.mockito.ArgumentCaptor.forClass(ProjectLaunchProfileService.UpsertCommand.class);
        verify(service).upsert(eq(PROJECT_ID), captor.capture(), eq(actor));
        assertThat(captor.getValue().name()).isEqualTo("Ночная сборка");
        assertThat(captor.getValue().flowCanonicalName()).isEqualTo("flow@1.0");
    }

    @Test
    void accessChangeRequiresExplicitShareState() {
        UUID profileId = UUID.randomUUID();
        var request = new ProjectLaunchProfileController.ProductOwnerAccessRequest(null, "artifacts", 1L);

        assertThatThrownBy(() -> controller.setProductOwnerAccess(PROJECT_ID, profileId, request, actor))
                .hasMessageContaining("shared_with_product_owner is required");
        verifyNoInteractions(service);
    }
}

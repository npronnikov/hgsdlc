package ru.hgd.sdlc.project;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.application.project.service.ProductOwnerFlowEligibility;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Именованные конфигурации запуска уровня проекта: ключ — имя в рамках проекта,
 * чтение по правам просмотра, запись по правам запуска; CAS по resource_version;
 * привязки адаптеров и артефакт-репозиторий валидируются жёстко.
 */
class ProjectLaunchProfileServiceTest {

    private static final String PROFILE_NAME = "Ночная сборка";
    private static final Instant BASE_TIME = Instant.parse("2026-10-01T00:00:00Z");

    private ProjectLaunchProfileRepository profiles;
    private ProjectRepository projectRepository;
    private ProjectRepositoryRefRepository projectRefs;
    private ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository workflowRepository;
    private ExternalAdapterConfigRepository adapterConfigs;
    private AuthorizationService authorization;
    private ProductOwnerFlowEligibility eligibility;
    private ExternalGateBindingService gateBindings;
    private ProjectLaunchProfileService service;

    private final UUID projectId = UUID.randomUUID();
    private final UUID teamId = UUID.randomUUID();
    private final User actor = enabledUser();
    private final Project project = project(ProjectStatus.ACTIVE);

    @BeforeEach
    void setUp() {
        profiles = mock(ProjectLaunchProfileRepository.class);
        projectRepository = mock(ProjectRepository.class);
        projectRefs = mock(ProjectRepositoryRefRepository.class);
        workflowRepository = mock(ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository.class);
        adapterConfigs = mock(ExternalAdapterConfigRepository.class);
        authorization = mock(AuthorizationService.class);
        eligibility = mock(ProductOwnerFlowEligibility.class);
        gateBindings = mock(ExternalGateBindingService.class);
        lenient().when(workflowRepository.findFirstByCanonicalName("flow@1.0"))
                .thenReturn(Optional.of(publishedFlow()));
        service = new ProjectLaunchProfileService(
                profiles, projectRepository, workflowRepository, projectRefs, adapterConfigs,
                authorization, new ObjectMapper(), eligibility, gateBindings);
        lenient().when(eligibility.requireLaunchable("flow@1.0")).thenReturn(mock(FlowModel.class));

        lenient().when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        lenient().when(projectRefs.findByProjectIdOrderByAliasAsc(projectId)).thenReturn(java.util.List.of(
                ProjectRepositoryEntity.builder().id(UUID.randomUUID()).projectId(projectId).alias("artifacts").build()));
        lenient().when(authorization.requireLaunchFromRunConsole(projectId, actor)).thenReturn(project);
        lenient().when(profiles.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(profiles.findByProjectIdAndName(eq(projectId), eq(PROFILE_NAME)))
                .thenReturn(Optional.empty());
        lenient().when(authorization.listAccessibleProjects(actor))
                .thenReturn(java.util.List.of(project));
    }

    private ProjectLaunchProfileService.UpsertCommand command(Map<String, String> bindings, Long version) {
        return new ProjectLaunchProfileService.UpsertCommand(
                PROFILE_NAME, "flow@1.0", "artifacts", "pr", "require_all_gates", bindings, version);
    }

    @Test
    void productOwnerSeesOnlySharedProfilesAndCannotReadClosedProfile() {
        User owner = enabledUser();
        owner.setTeamRole(ru.hgd.sdlc.domain.auth.TeamRole.PRODUCT_OWNER);
        owner.setTeamId(teamId);
        ProjectLaunchProfileEntity closed = existingProfile(1L);
        ProjectLaunchProfileEntity shared = existingProfile(1L);
        shared.setSharedWithProductOwner(true);
        when(profiles.findByProjectIdOrderByNameAsc(projectId)).thenReturn(java.util.List.of(closed, shared));
        when(profiles.findByIdAndProjectId(closed.getId(), projectId)).thenReturn(Optional.of(closed));
        when(authorization.requireProjectView(projectId, owner)).thenReturn(project);

        assertThat(service.listByProject(projectId, owner)).extracting(ProjectLaunchProfileService.ProfileView::id)
                .containsExactly(shared.getId());
        assertThatThrownBy(() -> service.get(projectId, closed.getId(), owner))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void productOwnerGlobalListAndSearchExcludeClosedProfiles() {
        User owner = enabledUser();
        owner.setTeamRole(ru.hgd.sdlc.domain.auth.TeamRole.PRODUCT_OWNER);
        owner.setTeamId(teamId);
        ProjectLaunchProfileEntity closed = existingProfile(1L);
        ProjectLaunchProfileEntity shared = existingProfile(1L);
        shared.setSharedWithProductOwner(true);
        when(authorization.listAccessibleProjects(owner)).thenReturn(java.util.List.of(project));
        when(profiles.findByProjectIdIn(java.util.List.of(projectId)))
                .thenReturn(java.util.List.of(closed, shared));

        assertThat(service.listAccessible(owner)).extracting(ProjectLaunchProfileService.ProfileView::id)
                .containsExactly(shared.getId());
        assertThat(service.search(PROFILE_NAME, owner)).extracting(ProjectLaunchProfileService.ProfileView::id)
                .containsExactly(shared.getId());
    }

    @Test
    void editingSharedProfileRevokesProductOwnerAccess() {
        ProjectLaunchProfileEntity stored = existingProfile(3L);
        stored.setSharedWithProductOwner(true);
        stored.setProductOwnerRepositoryAlias("artifacts");
        when(profiles.findByProjectIdAndName(projectId, PROFILE_NAME)).thenReturn(Optional.of(stored));

        service.upsert(projectId, command(Map.of(), 3L), actor);

        assertThat(stored.isSharedWithProductOwner()).isFalse();
        assertThat(stored.getProductOwnerRepositoryAlias()).isNull();
    }

    @Test
    void openingProfileRejectsStaleVersion() {
        ProjectLaunchProfileEntity stored = existingProfile(4L);
        when(profiles.findByIdAndProjectId(stored.getId(), projectId)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.setProductOwnerAccess(projectId, stored.getId(), true,
                "artifacts", 3L, actor)).isInstanceOf(ConflictException.class);
        verify(profiles, never()).save(stored);
    }

    @Test
    void openedProfileSuppliesSavedRunValues() {
        ProjectLaunchProfileEntity stored = existingProfile(4L);
        stored.setExternalGateBindingsJson("{\"gate-node\":\"jenkins@ci\"}");
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));
        when(profiles.findByIdAndProjectId(stored.getId(), projectId)).thenReturn(Optional.of(stored));
        when(authorization.requireLaunchFromProductUi(projectId, actor)).thenReturn(project);

        service.setProductOwnerAccess(projectId, stored.getId(), true, "artifacts", 4L, actor);
        var values = service.prepareProductOwnerRun(projectId, stored.getId(), 4L, actor);

        assertThat(values.flowCanonicalName()).isEqualTo("flow@1.0");
        assertThat(values.repositoryAlias()).isEqualTo("artifacts");
        assertThat(values.publishMode()).isEqualTo("pr");
        assertThat(values.gateMode()).isEqualTo("require_all_gates");
        assertThat(values.externalGateBindings()).containsExactlyInAnyOrderEntriesOf(Map.of("gate-node", "jenkins@ci"));
        verify(gateBindings, Mockito.times(2)).validateBindingPossible(eq(projectId), any(),
                eq(Map.of("gate-node", "jenkins@ci")));
    }

    @Test
    void revokedProfileCannotStartRun() {
        ProjectLaunchProfileEntity stored = existingProfile(4L);
        when(profiles.findByIdAndProjectId(stored.getId(), projectId)).thenReturn(Optional.of(stored));
        when(authorization.requireLaunchFromProductUi(projectId, actor)).thenReturn(project);

        assertThatThrownBy(() -> service.prepareProductOwnerRun(projectId, stored.getId(), 4L, actor))
                .isInstanceOf(NotFoundException.class);
    }


    @Test
    void upsertCreatesNamedProfileWithValidatedBindings() {
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));

        var view = service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), null), actor);

        assertThat(view.name()).isEqualTo(PROFILE_NAME);
        assertThat(view.flowCanonicalName()).isEqualTo("flow@1.0");
        assertThat(view.publishMode()).isEqualTo("pr");
        assertThat(view.gateMode()).isEqualTo("require_all_gates");
        assertThat(view.externalGateBindings()).containsEntry("gate-node", "jenkins@ci");
        assertThat(view.bindingsHealth()).singleElement()
                .satisfies(health -> {
                    assertThat(health.status()).isEqualTo("ok");
                    assertThat(health.adapterId()).isEqualTo("jenkins@ci");
                });
        assertThat(view.repositoryAliasStatus()).isEqualTo("ok");
        verify(authorization).requireLaunchFromRunConsole(projectId, actor);
    }

    @Test
    void nameIsRequiredSingleLineAndBounded() {
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withName(null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("name is required");
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withName("   "), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("name is required");
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withName("н".repeat(129)), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("name is required");
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withName("две\nстроки"), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("single line");
        // имя обрезается по краям: «  имя  » сохраняется как «имя»
        assertThat(service.upsert(projectId, command(Map.of(), null)
                        .withName("  " + PROFILE_NAME + "  "), actor).name())
                .isEqualTo(PROFILE_NAME);
    }

    @Test
    void twoNamesMayReferenceTheSameFlow() {
        // много конфигураций на один флоу — модель ключуется именем, а не парой (проект, флоу)
        lenient().when(profiles.findByProjectIdAndName(eq(projectId), eq("Вторая")))
                .thenReturn(Optional.empty());
        service.upsert(projectId, command(Map.of(), null), actor);
        var second = service.upsert(projectId, command(Map.of(), null).withName("Вторая"), actor);
        assertThat(second.name()).isEqualTo("Вторая");
        assertThat(second.flowCanonicalName()).isEqualTo("flow@1.0");
    }

    @Test
    void upsertRequiresMatchingResourceVersionForExistingName() {
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));
        when(profiles.findByProjectIdAndName(projectId, PROFILE_NAME))
                .thenReturn(Optional.of(existingProfile(7L)));

        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), null), actor))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), 6L), actor))
                .isInstanceOf(ConflictException.class);
        assertThatCode(() -> service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), 7L), actor))
                .doesNotThrowAnyException();
    }

    @Test
    void updateMayRepointConfigurationToAnotherFlow() {
        when(profiles.findByProjectIdAndName(projectId, PROFILE_NAME))
                .thenReturn(Optional.of(existingProfile(3L)));
        when(workflowRepository.findFirstByCanonicalName("flow@2.0"))
                .thenReturn(Optional.of(publishedFlow()));

        var view = service.upsert(projectId, command(Map.of(), 3L)
                .withFlowCanonicalName("flow@2.0"), actor);

        assertThat(view.flowCanonicalName()).isEqualTo("flow@2.0");
    }

    @Test
    void upsertRejectsForeignDisabledAndUnknownAdapters() {
        when(adapterConfigs.findById("jenkins@foreign"))
                .thenReturn(Optional.of(adapterWithTeam(ExternalAdapterStatus.ACTIVE, UUID.randomUUID())));
        when(adapterConfigs.findById("jenkins@disabled"))
                .thenReturn(Optional.of(adapter(ExternalAdapterStatus.DISABLED)));

        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("n", "jenkins@missing"), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("does not exist");
        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("n", "jenkins@foreign"), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("another team");
        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("n", "jenkins@disabled"), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("not ACTIVE");
    }

    @Test
    void upsertRejectsUnknownModesAndForeignRepositoryAlias() {
        assertThatThrownBy(() -> service.upsert(projectId, new ProjectLaunchProfileService.UpsertCommand(
                PROFILE_NAME, "flow@1.0", null, "webhook", "require_all_gates", Map.of(), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("publish_mode");
        assertThatThrownBy(() -> service.upsert(projectId, new ProjectLaunchProfileService.UpsertCommand(
                PROFILE_NAME, "flow@1.0", "unknown-repo", "pr", "require_all_gates", Map.of(), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("flow_repository_alias");
    }

    @Test
    void archivedProjectCannotSaveLaunchConfig() {
        when(authorization.requireLaunchFromRunConsole(projectId, actor)).thenReturn(project(ProjectStatus.ARCHIVED));
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("archived");
    }



    @Test
    void readRequiresProjectViewAndReportsStaleHealth() {
        when(authorization.requireProjectView(projectId, actor)).thenReturn(project);
        when(profiles.findByProjectIdOrderByNameAsc(projectId)).thenReturn(java.util.List.of(
                existingProfileWithBindings("{\"gate-node\":\"jenkins@gone\"}", "dropped-repo")));
        // адаптер исчез, репо-псевдоним удалён из проекта — health честно показывает stale
        when(adapterConfigs.findById("jenkins@gone")).thenReturn(Optional.empty());

        var views = service.listByProject(projectId, actor);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).bindingsHealth()).singleElement()
                .satisfies(health -> assertThat(health.status()).isEqualTo("missing"));
        assertThat(views.get(0).repositoryAliasStatus()).isEqualTo("missing");
        verify(authorization, never()).requireLaunchFromRunConsole(any(), any());
    }

    @Test
    void getReturnsFullProfileForExplicitSelectionInRunConsole() {
        when(authorization.requireProjectView(projectId, actor)).thenReturn(project);
        ProjectLaunchProfileEntity stored = existingProfileWithBindings(null, null);
        when(profiles.findByIdAndProjectId(stored.getId(), projectId)).thenReturn(Optional.of(stored));

        var view = service.get(projectId, stored.getId(), actor);

        assertThat(view.name()).isEqualTo(PROFILE_NAME);
        assertThat(view.publishMode()).isEqualTo("pr");
    }

    @Test
    void getRejectsProfileFromAnotherProject() {
        when(authorization.requireProjectView(projectId, actor)).thenReturn(project);
        UUID foreignProfileId = UUID.randomUUID();
        when(profiles.findByIdAndProjectId(foreignProfileId, projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(projectId, foreignProfileId, actor))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void listViewReportsStaleFlowHonestly() {
        when(authorization.requireProjectView(projectId, actor)).thenReturn(project);
        // флоу удалён после сохранения конфигурации — статус missing, а не молчаливое «всё ок»
        when(profiles.findByProjectIdOrderByNameAsc(projectId)).thenReturn(java.util.List.of(
                existingProfileWithBindings(null, null)));
        when(workflowRepository.findFirstByCanonicalName("flow@1.0")).thenReturn(Optional.empty());

        var views = service.listByProject(projectId, actor);

        assertThat(views.get(0).flowStatus()).isEqualTo("missing");
    }

    @Test
    void deleteRequiresLaunchRights() {
        ProjectLaunchProfileEntity stored = existingProfile(1L);
        when(profiles.findByIdAndProjectId(stored.getId(), projectId)).thenReturn(Optional.of(stored));

        service.delete(projectId, stored.getId(), actor);

        verify(authorization).requireLaunchFromRunConsole(projectId, actor);
        verify(profiles).deleteById(stored.getId());
    }

    @Test
    void mutationIsDeniedWithoutLaunchRights() {
        Mockito.doThrow(new ForbiddenException("PRODUCT_OWNER cannot launch from run console"))
                .when(authorization).requireLaunchFromRunConsole(projectId, actor);

        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null), actor))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.delete(projectId, UUID.randomUUID(), actor))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void upsertRejectsUnknownAndUnpublishedFlows() {
        when(workflowRepository.findFirstByCanonicalName("typo@9.9")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withFlowCanonicalName("typo@9.9"), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("Flow not found");

        ru.hgd.sdlc.domain.catalog.workflow.FlowVersion draft =
                ru.hgd.sdlc.domain.catalog.workflow.FlowVersion.builder()
                        .status(ru.hgd.sdlc.domain.catalog.workflow.FlowStatus.DRAFT)
                        .build();
        when(workflowRepository.findFirstByCanonicalName("draft@1.0")).thenReturn(Optional.of(draft));
        assertThatThrownBy(() -> service.upsert(projectId, command(Map.of(), null)
                .withFlowCanonicalName("draft@1.0"), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("not published");
    }

    @Test
    void upsertRejectsOversizedNodeIdKeys() {
        String hugeNode = "n".repeat(161);
        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of(hugeNode, "jenkins@ci"), null), actor))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("max 160");
    }

    @Test
    void concurrentUpdateLosingVersionRaceTurnsOptimisticFailureIntoConflict() {
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));
        when(profiles.findByProjectIdAndName(projectId, PROFILE_NAME))
                .thenReturn(Optional.of(existingProfile(7L)));
        // оба конкурента прошли CAS-проверку с версией 7; проигравший узнаёт на flush
        when(profiles.save(any())).thenThrow(new org.springframework.dao.OptimisticLockingFailureException("stale"));

        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), 7L), actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("resource_version");
    }

    @Test
    void concurrentFirstSaveTurnsUniqueViolationIntoConflict() {
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));
        // 8.2: маппится на 409 только известное ограничение uq_project_launch_profile
        when(profiles.save(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                "Unique index or primary key violation: UQ_PROJECT_LAUNCH_PROFILE PUBLIC.PUBLIC.PROJECT_LAUNCH_PROFILE"));

        assertThatThrownBy(() -> service.upsert(projectId,
                command(Map.of("gate-node", "jenkins@ci"), null), actor))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("concurrently");
    }

    @Test
    void searchMatchesByNameFlowAndProjectAcrossAccessibleProjects() {
        Project other = new Project();
        other.setId(UUID.randomUUID());
        other.setTeamId(teamId);
        other.setStatus(ProjectStatus.ACTIVE);
        other.setName("Payments Core");
        when(authorization.listAccessibleProjects(actor)).thenReturn(java.util.List.of(project, other));
        // наша — по имени конфигурации; чужого проекта — по имени проекта
        when(profiles.findByProjectIdIn(any())).thenReturn(java.util.List.of(
                existingProfileWithBindings(null, "artifacts"),
                foreignProfile(other.getId(), "release@2.0")));

        var byName = service.search("НОЧН", actor); // регистронезависимо
        assertThat(byName).hasSize(1);
        assertThat(byName.get(0).name()).isEqualTo(PROFILE_NAME);
        assertThat(byName.get(0).projectName()).isEqualTo(project.getName());

        var byProject = service.search("payments", actor);
        assertThat(byProject).hasSize(1);
        assertThat(byProject.get(0).name()).isEqualTo("Релиз");

        var byFlow = service.search("release@2", actor);
        assertThat(byFlow).hasSize(1);
        assertThat(byFlow.get(0).name()).isEqualTo("Релиз");
        org.mockito.Mockito.verify(authorization, org.mockito.Mockito.times(3))
                .listAccessibleProjects(actor);
    }

    @Test
    void searchEmptyAndOversizedQueriesReturnNothing() {
        assertThat(service.search(null, actor)).isEmpty();
        assertThat(service.search("   ", actor)).isEmpty();
        assertThat(service.search("x".repeat(101), actor)).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(profiles);
    }

    @Test
    void searchHidesProjectsOutsideActorScope() {
        // актёр видит только свой проект — конфигурации чужого не возвращаются
        when(authorization.listAccessibleProjects(actor)).thenReturn(java.util.List.of(project));
        Project foreign = new Project();
        foreign.setId(UUID.randomUUID());
        foreign.setTeamId(UUID.randomUUID());
        foreign.setStatus(ProjectStatus.ACTIVE);
        foreign.setName("Secret Project");
        when(profiles.findByProjectIdIn(any())).thenReturn(java.util.List.of(
                existingProfileWithBindings(null, null),
                foreignProfile(foreign.getId(), "hidden@1.0")));

        var results = service.search("1.0", actor); // совпадут оба flow, но чужой проект скрыт

        assertThat(results).hasSize(1);
        assertThat(results.get(0).projectId()).isEqualTo(projectId);
    }

    @Test
    void dropdownEnrichesRepeatedReferencesOncePerResponse() {
        var many = new java.util.ArrayList<ProjectLaunchProfileEntity>();
        for (int index = 0; index < 1000; index++) {
            many.add(existingProfileWithBindings("{\"one\":\"jenkins@ci\",\"two\":\"jenkins@ci\"}", "artifacts"));
        }
        when(profiles.findByProjectIdIn(any())).thenReturn(many);
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));

        var results = service.listAccessible(actor);

        assertThat(results).hasSize(1000);
        assertThat(results).allSatisfy(view -> {
            assertThat(view.flowStatus()).isEqualTo("ok");
            assertThat(view.repositoryAliasStatus()).isEqualTo("ok");
            assertThat(view.bindingsHealth()).allSatisfy(binding -> assertThat(binding.status()).isEqualTo("ok"));
        });
        verify(workflowRepository, Mockito.times(1)).findFirstByCanonicalName("flow@1.0");
        verify(projectRefs, Mockito.times(1)).findByProjectIdOrderByAliasAsc(projectId);
        verify(adapterConfigs, Mockito.times(1)).findById("jenkins@ci");
    }

    @Test
    void healthCacheIsScopedToTheResponseAndChecksTheProjectTeam() {
        Project other = new Project();
        other.setId(UUID.randomUUID());
        other.setTeamId(UUID.randomUUID());
        when(authorization.listAccessibleProjects(actor)).thenReturn(java.util.List.of(project, other));
        var own = existingProfileWithBindings("{\"gate\":\"jenkins@ci\"}", null);
        var foreign = foreignProfile(other.getId(), "flow@1.0");
        foreign.setExternalGateBindingsJson("{\"gate\":\"jenkins@ci\"}");
        when(profiles.findByProjectIdIn(any())).thenReturn(java.util.List.of(own, foreign));
        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.of(adapter(ExternalAdapterStatus.ACTIVE)));

        var first = service.listAccessible(actor);
        assertThat(first.stream().filter(view -> view.projectId().equals(projectId)).findFirst().orElseThrow()
                .bindingsHealth().get(0).status()).isEqualTo("ok");
        assertThat(first.stream().filter(view -> view.projectId().equals(other.getId())).findFirst().orElseThrow()
                .bindingsHealth().get(0).status()).isEqualTo("missing");
        verify(adapterConfigs, Mockito.times(1)).findById("jenkins@ci");

        when(adapterConfigs.findById("jenkins@ci")).thenReturn(Optional.empty());
        assertThat(service.listAccessible(actor)).allSatisfy(view ->
                assertThat(view.bindingsHealth().get(0).status()).isEqualTo("missing"));
        verify(adapterConfigs, Mockito.times(2)).findById("jenkins@ci");
        verify(workflowRepository, Mockito.times(2)).findFirstByCanonicalName("flow@1.0");
    }

    @Test
    void dropdownListsAllAccessibleProfilesWithoutTheSearchLimit() {
        java.util.List<ProjectLaunchProfileEntity> many = new java.util.ArrayList<>();
        for (int index = 0; index < 25; index++) {
            many.add(titledProfile("Конфигурация " + index, BASE_TIME.plusSeconds(index)));
        }
        many.add(foreignProfile(UUID.randomUUID(), "hidden@1.0"));
        when(profiles.findByProjectIdIn(any())).thenReturn(many);

        var results = service.listAccessible(actor);

        assertThat(results).hasSize(25);
        assertThat(results).allMatch(profile -> profile.projectId().equals(projectId));
        assertThat(results.get(0).name()).isEqualTo("Конфигурация 24");
        assertThat(results.get(24).name()).isEqualTo("Конфигурация 0");
    }

    @Test
    void searchCapsResultsAtTwentyNewestProfiles() {
        java.util.List<ProjectLaunchProfileEntity> many = new java.util.ArrayList<>();
        // входной порядок от старых к новым: лимит обязан отсекать старые строки,
        // а не первые N в порядке выдачи репозитория
        for (int index = 0; index < 25; index++) {
            many.add(titledProfile("Ночная сборка " + index, BASE_TIME.plusSeconds(index)));
        }
        when(profiles.findByProjectIdIn(any())).thenReturn(many);

        var results = service.search("ночн", actor);

        assertThat(results).hasSize(20);
        assertThat(results.get(0).name()).isEqualTo("Ночная сборка 24");
        assertThat(results.get(19).name()).isEqualTo("Ночная сборка 5");
    }

    @Test
    void searchOrdersResultsByUpdatedAtDescending() {
        when(profiles.findByProjectIdIn(any())).thenReturn(java.util.List.of(
                titledProfile("Ночная сборка старая", BASE_TIME),
                titledProfile("Ночная сборка новая", BASE_TIME.plusSeconds(600)),
                titledProfile("Ночная сборка средняя", BASE_TIME.plusSeconds(60))));

        var results = service.search("сборка", actor);

        assertThat(results).extracting(ProjectLaunchProfileService.ProfileView::name)
                .containsExactly("Ночная сборка новая", "Ночная сборка средняя", "Ночная сборка старая");
        assertThat(results).extracting(ProjectLaunchProfileService.ProfileView::updatedAt)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    private ProjectLaunchProfileEntity titledProfile(String name, Instant updatedAt) {
        ProjectLaunchProfileEntity entity = existingProfileWithBindings(null, null);
        entity.setName(name);
        entity.setUpdatedAt(updatedAt);
        return entity;
    }

    private ProjectLaunchProfileEntity foreignProfile(UUID projectId, String flow) {
        ProjectLaunchProfileEntity entity = ProjectLaunchProfileEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .name("Релиз")
                .flowCanonicalName(flow)
                .flowRepositoryAlias(null)
                .publishMode("branch")
                .gateMode("require_all_gates")
                .createdByUserId(UUID.randomUUID())
                .createdByUsername("tester")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        entity.setResourceVersion(1L);
        return entity;
    }

    private ru.hgd.sdlc.domain.catalog.workflow.FlowVersion publishedFlow() {
        return ru.hgd.sdlc.domain.catalog.workflow.FlowVersion.builder()
                .status(ru.hgd.sdlc.domain.catalog.workflow.FlowStatus.PUBLISHED)
                .lifecycleStatus(ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus.ACTIVE)
                .build();
    }

    private Project project(ProjectStatus status) {
        Project project = new Project();
        project.setId(projectId);
        project.setTeamId(teamId);
        project.setStatus(status);
        project.setName("Trio Project");
        return project;
    }

    private ExternalAdapterConfigEntity adapter(ExternalAdapterStatus status) {
        return adapterWithTeam(status, projectId);
    }

    private ExternalAdapterConfigEntity adapterWithTeam(ExternalAdapterStatus status, UUID adapterTeam) {
        return ExternalAdapterConfigEntity.builder()
                .id("jenkins@ci").projectId(adapterTeam).providerType("jenkins")
                .displayName("CI").configYaml("connection: {}").configSha256("x")
                .secretRef("mem://1").status(status)
                .createdAt(Instant.now()).updatedAt(Instant.now())
                .build();
    }

    private ProjectLaunchProfileEntity existingProfile(long version) {
        ProjectLaunchProfileEntity base = existingProfileWithBindings(null, null);
        ProjectLaunchProfileEntity entity = base.toBuilder().build();
        entity.setResourceVersion(version);
        return entity;
    }

    private ProjectLaunchProfileEntity existingProfileWithBindings(String bindingsJson, String repositoryAlias) {
        ProjectLaunchProfileEntity entity = ProjectLaunchProfileEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .name(PROFILE_NAME)
                .flowCanonicalName("flow@1.0")
                .flowRepositoryAlias(repositoryAlias)
                .publishMode("pr")
                .gateMode("require_all_gates")
                .externalGateBindingsJson(bindingsJson)
                .createdByUserId(UUID.randomUUID())
                .createdByUsername("tester")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        entity.setResourceVersion(1L);
        return entity;
    }

    private User enabledUser() {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("tester");
        user.setEnabled(true);
        return user;
    }
}

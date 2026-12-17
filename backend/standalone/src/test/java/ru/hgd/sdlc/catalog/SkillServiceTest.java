package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.skill.command.RequestSkillDeprecationCommand;
import ru.hgd.sdlc.application.catalog.skill.command.SaveSkillCommand;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class SkillServiceTest {

    private SkillRepository repository;
    private SkillPackageService mockSkillPackageService;
    private SkillService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(SkillRepository.class);
        mockSkillPackageService = Mockito.mock(SkillPackageService.class);
        service = new SkillService(
                repository,
                Mockito.mock(SkillTemplateService.class),
                Mockito.mock(PublicationService.class),
                mockSkillPackageService,
                Mockito.mock(ClockPort.class),
                CatalogTextLength.CODE_POINTS,
                Mockito.mock(ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.class)
        );
    }

    @Test
    void requestDeprecationFailsForNonActiveLifecycle() {
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("dev")
                .build();
        SkillVersion deprecatedSkill = SkillVersion.builder()
                .id(UUID.randomUUID())
                .skillId("test-skill")
                .version("1.0")
                .status(SkillStatus.PUBLISHED)
                .lifecycleStatus(SkillLifecycleStatus.DEPRECATED)
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();

        Mockito.when(repository.findFirstBySkillIdAndStatusOrderBySavedAtDesc("test-skill", SkillStatus.PUBLISHED))
                .thenReturn(Optional.of(deprecatedSkill));

        RequestSkillDeprecationCommand command = new RequestSkillDeprecationCommand("test-skill", user);

        Assertions.assertThrows(ValidationException.class, () -> service.requestDeprecation(command));
    }

    // ── Task 1: prefix validation removed ────────────────────────────────────
    // Strategy: mock SkillPackageService to throw IllegalStateException (sentinel).
    // BEFORE fix: save() throws ValidationException about prefix before reaching prepareForSave.
    // AFTER fix: save() reaches prepareForSave and throws IllegalStateException (sentinel).

    @Test
    void teamScopeAcceptsSkillIdWithoutTeamPrefix() {
        Mockito.when(mockSkillPackageService.prepareForSave(Mockito.any()))
                .thenThrow(new IllegalStateException("sentinel-reached-package-service"));

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveSkillCommand command = buildSkillCommand("my-skill", "team", user);

        Assertions.assertThrows(IllegalStateException.class, () -> service.save(command));
    }

    @Test
    void orgScopeAcceptsSkillIdWithTeamPrefix() {
        Mockito.when(mockSkillPackageService.prepareForSave(Mockito.any()))
                .thenThrow(new IllegalStateException("sentinel-reached-package-service"));

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveSkillCommand command = buildSkillCommand("team-my-skill", "organization", user);

        Assertions.assertThrows(IllegalStateException.class, () -> service.save(command));
    }

    @Test
    void saveAcceptsPlanSkillKind() {
        Mockito.when(mockSkillPackageService.prepareForSave(Mockito.any()))
                .thenThrow(new IllegalStateException("sentinel-reached-package-service"));

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveSkillCommand command = buildSkillCommand("plan-skill", "organization", user, "plan");

        Assertions.assertThrows(IllegalStateException.class, () -> service.save(command));
    }

    @Test
    void saveRejectsDescriptionLongerThan1024Characters() {
        Mockito.doThrow(new IllegalStateException("package service should not be reached"))
                .when(mockSkillPackageService)
                .prepareForSave(Mockito.any());

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveSkillCommand command = new SaveSkillCommand(
                "skill-id",
                "Test Skill",
                "a".repeat(1025),
                "skill-id",
                "claude",
                "TEAM01",
                "BACK",
                null,
                null,
                "team",
                null,
                null,
                null,
                null,
                null,
                List.of(new SkillFilePayload("SKILL.md", "# Skill\n\ncoding_agent: claude\n", null)),
                false,
                false,
                null,
                0L,
                user
        );

        Assertions.assertThrows(ValidationException.class, () -> service.save(command));
    }

    @Test
    void supplementaryCharactersFitPostgresNameLimit() {
        String name = "💡".repeat(128);
        var command = new SaveSkillCommand(
                "skill-id", name, "A description", "skill-id",
                "claude", "TEAM01", "BACK", null, null, "team",
                null, null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", "# Skill", false)),
                false, false, null, 0L, buildUser(Role.FLOW_CONFIGURATOR)
        );
        Mockito.when(mockSkillPackageService.prepareForSave(command.files()))
                .thenReturn(new SkillPackageService(CatalogTextLength.CODE_POINTS).prepareForSave(command.files()));
        Mockito.when(repository.save(Mockito.any(SkillVersion.class))).thenAnswer(call -> call.getArgument(0));

        Assertions.assertEquals(name, service.save(command).value().getName());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private SaveSkillCommand buildSkillCommand(String skillId, String scope, User user) {
        return buildSkillCommand(skillId, scope, user, null);
    }

    private SaveSkillCommand buildSkillCommand(String skillId, String scope, User user, String skillKind) {
        return new SaveSkillCommand(
                skillId, "Test Skill", "A description", skillId,
                "claude", "TEAM01", "BACK", null, skillKind, scope,
                null, null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", "# Skill\n\ncoding_agent: claude\n", null)),
                false, false, null, 0L, user
        );
    }

    private User buildUser(Role role) {
        return User.builder()
                .id(UUID.randomUUID())
                .username("fc-user")
                .roles(Set.of(role))
                .build();
    }
}

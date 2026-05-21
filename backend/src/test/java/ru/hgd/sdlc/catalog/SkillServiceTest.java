package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.application.catalog.skill.command.RequestSkillDeprecationCommand;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class SkillServiceTest {

    private SkillRepository repository;
    private SkillService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(SkillRepository.class);
        service = new SkillService(
                repository,
                Mockito.mock(SkillTemplateService.class),
                Mockito.mock(PublicationService.class),
                Mockito.mock(SkillPackageService.class),
                Mockito.mock(ClockPort.class)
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
}

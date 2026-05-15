package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.rule.RuleService;
import ru.hgd.sdlc.application.catalog.rule.RuleTemplateService;
import ru.hgd.sdlc.application.catalog.rule.command.SaveRuleCommand;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

class RuleServiceTest {

    private RuleRepository repository;
    private RuleService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(RuleRepository.class);
        service = new RuleService(
                repository,
                Mockito.mock(RuleTemplateService.class),
                Mockito.mock(PublicationService.class),
                Mockito.mock(ClockPort.class)
        );
    }

    @Test
    void saveRejectsResourceVersionMismatchWhenDraftExists() {
        RuleVersion existingDraft = RuleVersion.builder()
                .id(UUID.randomUUID())
                .ruleId("test-rule")
                .version("0.1")
                .canonicalName("test-rule@0.1")
                .status(RuleStatus.DRAFT)
                .publicationStatus(PublicationStatus.DRAFT)
                .resourceVersion(5L)
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();

        Mockito.when(repository.findByRuleIdOrderBySavedAtDesc("test-rule"))
                .thenReturn(List.of(existingDraft));

        SaveRuleCommand command = new SaveRuleCommand(
                "test-rule", "Test Rule", "A description", "test-rule",
                "claude", null, "BACK", null, "architecture", "organization",
                null, null, null, null, null,
                "# Rule content\n\nSome instructions.", false, false,
                null, 0L, null
        );

        Assertions.assertThrows(ConflictException.class, () -> service.save(command));
    }
}

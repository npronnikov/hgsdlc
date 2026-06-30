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
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

class RuleServiceTest {

    private RuleRepository repository;
    private PublicationService mockPublicationService;
    private ClockPort mockClock;
    private RuleService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(RuleRepository.class);
        mockPublicationService = Mockito.mock(PublicationService.class);
        mockClock = Mockito.mock(ClockPort.class);
        service = new RuleService(
                repository,
                Mockito.mock(RuleTemplateService.class),
                mockPublicationService,
                mockClock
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

    // ── Task 1: prefix validation removed ────────────────────────────────────

    @Test
    void teamScopeAcceptsRuleIdWithoutTeamPrefix() {
        String ruleId = "my-rule";
        setupValidRuleMocks(ruleId);

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveRuleCommand command = buildRuleCommand(ruleId, "team", false, user);

        Assertions.assertDoesNotThrow(() -> service.save(command));
    }

    @Test
    void orgScopeAcceptsRuleIdWithTeamPrefix() {
        String ruleId = "team-my-rule";
        setupValidRuleMocks(ruleId);

        User user = buildUser(Role.FLOW_CONFIGURATOR);
        SaveRuleCommand command = buildRuleCommand(ruleId, "organization", false, user);

        Assertions.assertDoesNotThrow(() -> service.save(command));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void setupValidRuleMocks(String ruleId) {
        Mockito.when(repository.findByRuleIdOrderBySavedAtDesc(ruleId)).thenReturn(List.of());
        Mockito.when(mockClock.now()).thenReturn(Instant.now());
        RuleVersion saved = RuleVersion.builder()
                .id(UUID.randomUUID()).ruleId(ruleId).version("0.1")
                .canonicalName(ruleId + "@0.1")
                .status(RuleStatus.DRAFT)
                .savedAt(Instant.now()).savedBy("fc-user")
                .build();
        Mockito.when(repository.save(Mockito.any())).thenReturn(saved);
    }

    private SaveRuleCommand buildRuleCommand(String ruleId, String scope, boolean publish, User user) {
        return new SaveRuleCommand(
                ruleId, "Test Rule", "A description", ruleId,
                "claude", null, "BACK", null, "architecture", scope,
                null, null, null, null, null,
                "# Rule content\n\nSome instructions.", publish, false,
                null, 0L, user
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

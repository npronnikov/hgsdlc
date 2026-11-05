package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.application.catalog.skill.command.SaveSkillCommand;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.catalog.subagent.SubagentService;
import ru.hgd.sdlc.application.catalog.subagent.command.SaveSubagentCommand;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowService;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;

import java.time.Instant;
import java.util.List;

/**
 * V01–V04/V12/V14: границы сохраняемых значений каталога — limit проходит,
 * limit+1 отклоняется violation'ом с путём поля, ресурс не мутируется.
 */
class CatalogStorageLimitsTest {

    private WorkflowRepository flowRepository;
    private FlowService flowService;
    private SkillRepository skillRepository;
    private SkillService skillService;
    private SubagentRepository subagentRepository;
    private SubagentService subagentService;

    @BeforeEach
    void setUp() {
        JsonSchemaValidator schemaValidator = new JsonSchemaValidator(
                new com.fasterxml.jackson.databind.ObjectMapper());
        flowRepository = Mockito.mock(WorkflowRepository.class);
        flowService = new FlowService(
                flowRepository,
                Mockito.mock(ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository.class),
                Mockito.mock(ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository.class),
                new McpFlowReferenceValidator(Mockito.mock(McpServerSettingsRepository.class)),
                new FlowYamlParser(schemaValidator),
                new FlowValidator(),
                Mockito.mock(PublicationService.class),
                () -> Instant.now());
        skillRepository = Mockito.mock(SkillRepository.class);
        Mockito.when(skillRepository.save(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        skillService = new SkillService(
                skillRepository,
                Mockito.mock(SkillTemplateService.class),
                Mockito.mock(PublicationService.class),
                new SkillPackageService(),
                () -> Instant.now());
        subagentRepository = Mockito.mock(SubagentRepository.class);
        Mockito.when(subagentRepository.save(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        subagentService = new SubagentService(
                subagentRepository,
                Mockito.mock(PublicationService.class),
                () -> Instant.now());
    }

    private static String flowYaml(String description) {
        return """
                id: check-flow
                version: "1.0"
                canonical_name: check-flow@1.0
                title: Check flow
                description: %s
                start_node_id: review
                failure_node_id: done
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: product_owner
                    reviewers: [dev, qa]
                    on_approve: {transition: done}
                    on_rework: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(description);
    }

    private SaveFlowCommand saveFlow(String yaml) {
        return new SaveFlowCommand(
                "check-flow", "check-flow", "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, yaml,
                false, false, null, 0L, tester());
    }

    @Test
    void flowSaveAcceptsDescriptionAtLimitAndRejectsOverflow() {
        flowService.save(saveFlow(flowYaml("d".repeat(1024))));
        Mockito.verify(flowRepository).save(Mockito.any());

        Mockito.reset(flowRepository);
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> flowService.save(saveFlow(flowYaml("d".repeat(1025)))));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/flow_yaml/description", 1024),
                "expected max_length violation on /flow_yaml/description, got: " + ex.getViolations());
        Mockito.verify(flowRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void flowSaveRejectsCanonicalNameSuffixOverflowTiedToIdentifier() {
        String longId = "a".repeat(253); // 253 + "@0.1" = 257 > 255
        String yaml = flowYaml("ok").replace("id: check-flow", "id: " + longId);
        SaveFlowCommand command = new SaveFlowCommand(
                longId, longId, "claude", null, "BACK",
                null, null, null, "organization", null,
                null, null, null, null, yaml,
                false, false, null, 0L, tester());

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> flowService.save(command));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/flow_id", 255),
                "canonical overflow must be tied to /flow_id, got: " + ex.getViolations());
        Mockito.verify(flowRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void readOnlyValidationReportsLongNodeIdWithoutMutations() {
        String longId = "n".repeat(256);
        String yaml = flowYaml("ok").replace("- id: review", "- id: " + longId)
                .replace("start_node_id: review", "start_node_id: " + longId);

        var result = flowService.validate(yaml);

        Assertions.assertFalse(result.valid());
        Assertions.assertNotNull(result.violations());
        Assertions.assertTrue(result.violations().stream().anyMatch(v ->
                        "max_length".equals(v.get("code"))
                                && String.valueOf(v.get("path")).matches("/flow_yaml/nodes/\\d+/id")),
                "node id violation with node path expected, got: " + result.violations());
        Mockito.verifyNoInteractions(flowRepository);
    }

    @Test
    void skillSaveRejectsNullFileItemWithIndexPath() {
        SaveSkillCommand command = new SaveSkillCommand(
                "my-skill", "My skill", "desc", "my-skill", "claude", "team-a", "BACK",
                List.of(), null, "organization", null, null, null, null, null,
                java.util.Arrays.asList((SkillFilePayload) null), false, false, null, 0L, tester());

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> skillService.save(command));
        Assertions.assertTrue(hasViolation(ex, "required", "/files/0", null),
                "expected required violation at /files/0, got: " + ex.getViolations());
    }

    @Test
    void skillSaveRejectsOversizedNameAndKeepsDescriptionCapViolation() {
        SaveSkillCommand command = new SaveSkillCommand(
                "my-skill", "n".repeat(256), "d".repeat(1025), "my-skill", "claude", "team-a", "BACK",
                List.of(), null, "organization", null, null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", "# skill", null)), false, false, null, 0L, tester());

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> skillService.save(command));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/description", 1024),
                "description cap must carry a violation, got: " + ex.getViolations());
    }

    @Test
    void subagentSaveAcceptsDescriptionAtLimitAndRejectsOverflow() {
        SaveSubagentCommand ok = subagent("d".repeat(512));
        subagentService.save(ok);
        Mockito.verify(subagentRepository).save(Mockito.any());

        Mockito.reset(subagentRepository);
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> subagentService.save(subagent("d".repeat(513))));
        Assertions.assertTrue(hasViolation(ex, "max_length", "/description", 512),
                "expected max_length on /description with max=512, got: " + ex.getViolations());
        Mockito.verify(subagentRepository, Mockito.never()).save(Mockito.any());
    }

    private SaveSubagentCommand subagent(String description) {
        return new SaveSubagentCommand(
                "my-agent", "My agent", description, "my-agent", "claude", "team-a", "BACK",
                List.of(), "organization", null, null, null, null, null,
                "# agent", false, false, null, 0L, tester());
    }

    private static ru.hgd.sdlc.domain.auth.User tester() {
        return ru.hgd.sdlc.domain.auth.User.builder()
                .id(java.util.UUID.randomUUID())
                .username("tester")
                .displayName("Tester")
                .build();
    }

    private static boolean hasViolation(ValidationException ex, String code, String path, Integer max) {
        List<ValidationViolation> violations = ex.getViolations();
        if (violations == null) {
            return false;
        }
        return violations.stream().anyMatch(v -> code.equals(v.code())
                && path.equals(v.path())
                && (max == null || max.equals(v.params().get("max"))));
    }
}

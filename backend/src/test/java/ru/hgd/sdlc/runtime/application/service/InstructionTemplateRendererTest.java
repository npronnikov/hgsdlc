package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Map;
import java.util.UUID;

class InstructionTemplateRendererTest {

    private final InstructionTemplateRenderer renderer = new InstructionTemplateRenderer();

    @Test
    void plainInstructionWithoutFtlIsUnchanged() {
        String instruction = "Proceed with implementation and run tests.";
        String rendered = renderer.renderInstruction(instruction, Map.of("step", Map.of()));
        Assertions.assertEquals(instruction, rendered);
    }

    @Test
    void supportsIfElseWithStepContext() {
        String instruction = """
                <#if step.ai_review.verdict == "rework">
                Fix: ${step.ai_review.rework_instruction!"(empty)"}
                <#else>
                Proceed.
                </#if>
                """;
        Map<String, Object> model = Map.of(
                "step",
                Map.of(
                        "ai_review",
                        Map.of(
                                "verdict", "rework",
                                "rework_instruction", "Adjust validation and retry"
                        )
                )
        );

        String rendered = renderer.renderInstruction(instruction, model);
        Assertions.assertTrue(rendered.contains("Fix: Adjust validation and retry"));
    }

    @Test
    void supportsBracketNotationForHyphenatedStepIds() {
        String instruction = """
                Title: ${step["command-render-run-env"].demo_title}
                """;
        Map<String, Object> model = Map.of(
                "step",
                Map.of(
                        "command-render-run-env",
                        Map.of("demo_title", "Run and env template rendering")
                )
        );

        String rendered = renderer.renderInstruction(instruction, model);

        Assertions.assertTrue(rendered.contains("Title: Run and env template rendering"));
    }

    @Test
    void supportsDefaultFallbackOperator() {
        String instruction = "Fix: ${step.ai_review.rework_instruction!\"(empty)\"}";
        Map<String, Object> model = Map.of(
                "step",
                Map.of("ai_review", Map.of("verdict", "rework"))
        );

        String rendered = renderer.renderInstruction(instruction, model);
        Assertions.assertEquals("Fix: (empty)", rendered);
    }

    @Test
    void missingVariableThrowsTemplateVarUnresolved() {
        String instruction = "${step.ai_review.verdict}";

        InstructionTemplateRenderer.TemplateRenderException ex = Assertions.assertThrows(
                InstructionTemplateRenderer.TemplateRenderException.class,
                () -> renderer.renderInstruction(instruction, Map.of("step", Map.of()))
        );

        Assertions.assertEquals("TEMPLATE_VAR_UNRESOLVED", ex.getErrorCode());
    }

    @Test
    void invalidTemplateSyntaxThrowsTemplateSyntaxError() {
        String instruction = "<#if step.ai_review.verdict == \"rework\">Fix";

        InstructionTemplateRenderer.TemplateRenderException ex = Assertions.assertThrows(
                InstructionTemplateRenderer.TemplateRenderException.class,
                () -> renderer.renderInstruction(instruction, Map.of("step", Map.of()))
        );

        Assertions.assertEquals("TEMPLATE_SYNTAX_ERROR", ex.getErrorCode());
    }

    @Test
    void rendersEnvValueFromResolverModel() {
        StepContextResolver resolver = new StepContextResolver(
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                new ObjectMapper()
        );
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .environmentJson("{\"ticket\":\"ABC-1\"}")
                .build();
        Map<String, Object> model = resolver.resolve(run, null);

        String rendered = renderer.renderInstruction("Ticket: ${env.ticket}", model);

        Assertions.assertTrue(rendered.contains("Ticket: ABC-1"));
    }

    @Test
    void renderTemplateUsesFreemarkerModel() {
        String rendered = renderer.renderTemplate(
                "publication",
                "Run ${run.id} ticket ${step.ai_clarify.ticket}",
                Map.of(
                        "run", Map.of("id", "run-1"),
                        "step", Map.of("ai_clarify", Map.of("ticket", "HG-42"))
                )
        );

        Assertions.assertEquals("Run run-1 ticket HG-42", rendered);
    }

    @Test
    void renderTemplateFailsOnMissingPublicationVariable() {
        InstructionTemplateRenderer.TemplateRenderException ex = Assertions.assertThrows(
                InstructionTemplateRenderer.TemplateRenderException.class,
                () -> renderer.renderTemplate("publication", "${step.ai_clarify.ticket}", Map.of("step", Map.of()))
        );

        Assertions.assertEquals("TEMPLATE_VAR_UNRESOLVED", ex.getErrorCode());
    }

    @Test
    void validateTemplateSyntaxDoesNotRequireModelValues() {
        Assertions.assertDoesNotThrow(() -> renderer.validateTemplateSyntax(
                "publication",
                "${step.custom_node.custom_field}: ${run.flow}"
        ));
    }
}

package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillContentValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;

class CatalogValidationServiceTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"---\n{}\n---\nBody", "---\ndescription: ''\n---\nBody"})
    void importRequiresNonemptyDescription(String markdown) {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class), new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0", markdown, "checksum", List.of(),
                Map.of("coding_agent", "qwen")
        );

        Assertions.assertThrows(ValidationException.class, () -> service.validateSkill(metadata));
    }

    @Test
    void importAcceptsLegacyDescriptionFromSkillWhenCatalogMetadataOmitsIt() {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class), new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0", "---\ndescription: Legacy catalog example\n---\nBody\n",
                "checksum", List.of(), Map.of("coding_agent", "qwen")
        );

        Assertions.assertDoesNotThrow(() -> service.validateSkill(metadata));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"id", "version", "canonical_name", "name", "description"})
    void importRejectsNonStringCommonFieldEvenWhenMetadataProvidesFallback(String field) {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class),
                new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0",
                "---\n" + field + ": [invalid, type]\n---\nBody\n",
                "checksum", List.of(), Map.of("description", "Platform metadata", "coding_agent", "qwen")
        );

        Assertions.assertThrows(ValidationException.class, () -> service.validateSkill(metadata));
    }

    @Test
    void importFillsMissingCommonFieldsFromMetadataAndAllowsAdditionalFields() {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class), new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0", "---\ncustom_mode: review\n---\nBody\n",
                "checksum", List.of(), Map.of("description", "Platform metadata", "coding_agent", "qwen")
        );

        Assertions.assertDoesNotThrow(() -> service.validateSkill(metadata));
    }

    @Test
    void importRejectsFrontmatterDescriptionLongerThan1024EvenWithValidMetadata() {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class), new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0", "---\ndescription: " + "a".repeat(1025) + "\n---\nBody\n",
                "checksum", List.of(), Map.of("description", "Platform metadata", "coding_agent", "qwen")
        );

        Assertions.assertThrows(ValidationException.class, () -> service.validateSkill(metadata));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"# Missing frontmatter", "---\nname: [broken\n---\nBody", "---\n- not-an-object\n---\nBody"})
    void importStillRejectsMalformedFrontmatter(String markdown) {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class), new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );
        ParsedMetadata metadata = new ParsedMetadata(
                "skill", "repository-skill", "1.0", "repository-skill@1.0", "Repository skill",
                "skills/repository-skill/1.0", markdown, "checksum", List.of(),
                Map.of("description", "Platform metadata", "coding_agent", "qwen")
        );

        Assertions.assertThrows(ValidationException.class, () -> service.validateSkill(metadata));
    }

    @Test
    void validateSkillRejectsDescriptionLongerThan1024Characters() {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class),
                new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig(),
                new SkillContentValidator(new JsonSchemaValidator(new ObjectMapper()))
        );

        ParsedMetadata metadata = new ParsedMetadata(
                "skill",
                "skill-id",
                "1.0",
                "skill-id@1.0",
                "Skill",
                "skills/skill-id/1.0",
                "---\n{}\n---\n# Skill\n",
                "checksum",
                List.of(),
                Map.of("description", "a".repeat(1025), "coding_agent", "qwen")
        );

        Assertions.assertThrows(ValidationException.class, () -> service.validateSkill(metadata));
    }
}

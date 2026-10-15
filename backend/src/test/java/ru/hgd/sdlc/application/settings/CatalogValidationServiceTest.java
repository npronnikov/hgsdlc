package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;

class CatalogValidationServiceTest {

    @Test
    void validateSkillRejectsDescriptionLongerThan1024Characters() {
        CatalogValidationService service = new CatalogValidationService(
                Mockito.mock(FlowYamlParser.class),
                new JsonSchemaValidator(new ObjectMapper()),
                AgentTemplateLoaderTestSupport.fromApplicationConfig()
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

package ru.hgd.sdlc.application.catalog.skill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.content.MarkdownFrontmatterParser;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
public class SkillContentValidator {
    private final JsonSchemaValidator schemaValidator;
    private final MarkdownFrontmatterParser frontmatterParser = new MarkdownFrontmatterParser();

    public SkillContentValidator(JsonSchemaValidator schemaValidator) {
        this.schemaValidator = schemaValidator;
    }

    public void validate(String markdown, Metadata metadata) {
        MarkdownFrontmatterParser.ParsedMarkdown parsed;
        try {
            parsed = frontmatterParser.parse(markdown);
        } catch (ValidationException ex) {
            throw new ValidationException("Catalog skill markdown is invalid: "
                    + metadata.canonicalName() + ": " + ex.getMessage());
        }
        ObjectNode frontmatter = parsed.frontmatter().deepCopy();
        putIfMissing(frontmatter, "id", metadata.id());
        putIfMissing(frontmatter, "version", metadata.version());
        putIfMissing(frontmatter, "canonical_name", metadata.canonicalName());
        putIfMissing(frontmatter, "name", metadata.name());
        putIfMissing(frontmatter, "description", metadata.description());
        try {
            schemaValidator.validate(frontmatter, "schemas/skill.schema.json");
        } catch (ValidationException ex) {
            throw new ValidationException("Catalog skill content does not match schema: "
                    + metadata.canonicalName() + ": " + ex.getMessage());
        }
    }

    private void putIfMissing(ObjectNode node, String fieldName, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        JsonNode existing = node.get(fieldName);
        if (existing == null || existing.isNull() || (existing.isTextual() && existing.asText().isBlank())) {
            node.put(fieldName, value);
        }
    }

    public record Metadata(String id, String version, String canonicalName, String name, String description) {
    }
}

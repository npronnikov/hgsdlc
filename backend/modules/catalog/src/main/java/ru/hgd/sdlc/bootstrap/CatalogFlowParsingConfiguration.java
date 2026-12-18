package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

@Import({FlowYamlParser.class, JsonSchemaValidator.class})
public class CatalogFlowParsingConfiguration {
}

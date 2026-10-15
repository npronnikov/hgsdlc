package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.McpFormat;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Service
public class McpServerPreviewService {
    private final AgentTemplateLoader agents;
    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final ObjectMapper objectMapper;
    private final List<AgentMcpConfigRenderer> renderers;

    public McpServerPreviewService(
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            ObjectMapper objectMapper,
            List<AgentMcpConfigRenderer> renderers,
            AgentTemplateLoader agents
    ) {
        this.agents = agents;
        this.normalizer = normalizer;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.renderers = renderers == null ? List.of() : List.copyOf(renderers);
    }

    public McpServerPreviewResult render(RenderMcpServerPreviewCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String codingAgent = agents.requireSupported(command.codingAgent());
        if (codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        AgentMcpConfigRenderer renderer = renderers.stream()
                .filter(candidate -> candidate.format() == agents.descriptor(codingAgent).getMcp().getFormat())
                .findFirst()
                .orElseThrow(() -> new ValidationException("Unsupported coding_agent: " + codingAgent));

        String canonicalName = normalizer.normalizeCanonicalName(command.canonicalName());
        JsonNode config = withServerName(command.config(), canonicalName);
        validator.validate(canonicalName, config);
        McpTransport transport = validator.resolveTransport(config);
        McpRunSnapshot.Setting setting = new McpRunSnapshot.Setting(transport, config, List.of());

        RenderedMcpConfig rendered = renderer.render(agents.mcpRequest(
                codingAgent,
                Path.of("/project"),
                Path.of("/run"),
                Map.of(canonicalName, setting),
                List.of(canonicalName)
        ));
        Map.Entry<Path, String> previewFile = rendered.filesToWrite().entrySet().stream()
                .findFirst()
                .orElseThrow(() -> new ValidationException("MCP preview renderer returned no files"));
        String path = LogicalPathUtil.toSlashString(previewFile.getKey());
        String format = renderer.format() == McpFormat.TOML ? "toml" : "json";
        return new McpServerPreviewResult(
                codingAgent,
                format,
                path,
                formatContent(format, previewFile.getValue()),
                rendered.additionalCliArgs()
        );
    }

    private JsonNode withServerName(JsonNode config, String canonicalName) {
        if (config == null || !config.isObject()) {
            return config;
        }
        ObjectNode copy = config.deepCopy();
        copy.put("server_name", canonicalName);
        return copy;
    }

    private String formatContent(String format, String content) {
        if (!"json".equals(format)) {
            return content;
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(objectMapper.readTree(content))
                    .replace("\r\n", "\n");
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to format MCP preview JSON");
        }
    }
}

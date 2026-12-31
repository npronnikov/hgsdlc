package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Writes the Responses provider and external catalog into a fresh private CODEX_HOME. */
public final class CodexModelCatalogWriter {
    private static final ObjectMapper JSON = new ObjectMapper();

    private CodexModelCatalogWriter() {}

    public static void write(Path home, String baseUrl, List<String> ids, String initialModel) throws IOException {
        var catalog = home.resolve("models.json").toAbsolutePath();
        var root = JSON.createObjectNode();
        var models = root.putArray("models");
        for (String id : ids) {
            models.add(model(id, models.size()));
        }
        Files.writeString(catalog, root.toString());

        // Quoted JSON strings escape quotes, backslashes and line breaks in TOML basic strings.
        var config = """
                model = %s
                model_provider = "gateway"
                model_catalog_json = %s

                [model_providers.gateway]
                name = "Gateway"
                base_url = %s
                wire_api = "responses"
                env_key = "CODEX_API_KEY"

                """.formatted(JSON.writeValueAsString(initialModel), JSON.writeValueAsString(catalog.toString()),
                        JSON.writeValueAsString(baseUrl));
        Files.writeString(home.resolve("config.toml"), config + McpWorkspaceMaterializer.CODEX_DEFAULTS_TOML);
    }

    private static ObjectNode model(String id, int priority) {
        var model = JSON.createObjectNode()
                .put("slug", id)
                .put("display_name", id)
                .put("description", id)
                .put("priority", priority)
                .put("visibility", "list")
                .put("supported_in_api", true)
                .put("base_instructions", "")
                .put("shell_type", "disabled")
                .put("supports_parallel_tool_calls", false)
                .put("supports_reasoning_summaries", false)
                .put("support_verbosity", false);
        model.putArray("input_modalities").add("text");
        model.putArray("experimental_supported_tools");
        // Codex requires a tool output limit. This is a client policy, independent of context size.
        model.putObject("truncation_policy").put("mode", "tokens").put("limit", 10_000);
        // codex-acp 2.6 enumerates one variant per effort, including for non-reasoning models.
        model.putArray("supported_reasoning_levels").addObject()
                .put("effort", "none").put("description", "No reasoning");
        return model;
    }
}

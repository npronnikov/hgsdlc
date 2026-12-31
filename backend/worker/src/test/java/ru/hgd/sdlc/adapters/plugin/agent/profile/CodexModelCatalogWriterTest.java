package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CodexModelCatalogWriterTest {
    @TempDir Path home;

    @Test
    void writesOneResponsesProviderAndOnlyGatewayModels() throws IOException {
        var ids = List.of("external/alpha", "Beta", "gamma");
        CodexModelCatalogWriter.write(home, "https://example.org/openai/v1", ids, "Beta");

        var config = Files.readString(home.resolve("config.toml"));
        var catalog = home.resolve("models.json").toAbsolutePath();
        assertThat(config).containsOnlyOnce("[model_providers.")
                .contains("model = \"Beta\"", "model_provider = \"gateway\"",
                        "model_catalog_json = \"" + catalog + "\"", "[model_providers.gateway]",
                        "wire_api = \"responses\"", "env_key = \"CODEX_API_KEY\"",
                        "base_url = \"https://example.org/openai/v1\"", "multi_agent = true");
        var models = new ObjectMapper().readTree(catalog.toFile()).required("models");
        assertThat(models).extracting(model -> model.required("slug").asText()).containsExactlyElementsOf(ids);
        for (var model : models) {
            assertThat(model.required("supported_reasoning_levels"))
                    .extracting(level -> level.required("effort").asText()).containsExactly("none");
            assertThat(model.has("context_window")).isFalse();
            assertThat(model.required("experimental_supported_tools")).isEmpty();
        }
        assertThat(models.toString()).doesNotContain("CODEX_API_KEY", "example.org", "gateway.key");
    }
}

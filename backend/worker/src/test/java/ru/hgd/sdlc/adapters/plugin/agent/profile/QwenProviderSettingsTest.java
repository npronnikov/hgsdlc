package ru.hgd.sdlc.adapters.plugin.agent.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QwenProviderSettingsTest {
    @TempDir Path root;

    @Test
    void bothClientsUseIdenticalPrivateProvidersAndIsolatedEnvironments() throws Exception {
        Files.writeString(root.resolve("key"), "fixture-chosen");
        var yaml = Files.writeString(root.resolve("profile.yaml"), """
                qwen:
                  connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: first}
                gigacode:
                  connection: {baseUrl: https://example.org, apiKeyFile: key, defaultModel: first}
                """);
        var profile = AgentProfileLoader.load(yaml.toString(), "profile", true);
        var mapper = new ObjectMapper();
        var catalog = new AgentModelCatalog(List.of("first", "second"), "first");
        var workspace = Files.createDirectory(root.resolve("workspace"));
        String previous = null;
        for (String agent : List.of("qwen", "gigacode")) {
            var builder = new ProcessBuilder("bash", "-lc", "fixture");
            var env = builder.environment();
            env.clear();
            env.put("QWEN_RUNTIME_DIR", "runtime");
            env.put("GIGACODE_RUNTIME_DIR", "runtime");
            try (var launch = new AgentLaunchProfile(profile, agent, workspace, mapper, catalog)) {
                launch.prepare(builder, "fixture", false);
                var own = agent.equals("qwen") ? "QWEN" : "GIGACODE";
                var other = agent.equals("qwen") ? "GIGACODE" : "QWEN";
                assertThat(env).containsEntry(own + "_HOME", launch.home().toString())
                        .containsEntry(own + "_RUNTIME_DIR", "runtime")
                        .containsEntry("OPENAI_API_KEY", "fixture-chosen")
                        .doesNotContainKeys(other + "_HOME", other + "_RUNTIME_DIR");
                var json = Files.readString(launch.home().resolve("settings.json"));
                assertThat(json).doesNotContain("fixture-chosen");
                var config = mapper.readTree(json);
                assertThat(config.at("/modelProviders/anthropic").size()).isEqualTo(2);
                assertThat(config.at("/modelProviders/anthropic/1/id").asText()).isEqualTo("second");
                assertThat(config.at("/model/name").asText()).isEqualTo("first");
                if (previous != null) assertThat(json).isEqualTo(previous);
                previous = json;
            }
        }
    }
}

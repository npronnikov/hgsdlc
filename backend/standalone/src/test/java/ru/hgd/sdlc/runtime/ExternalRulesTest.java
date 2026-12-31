package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class ExternalRulesTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;

    private JsonNode rules(String key, String search) throws Exception {
        var request = get("/api/external/v1/rules").header("Authorization", "ApiKey " + key)
                .param("search", search);
        var result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data").path("items");
    }

    @Test
    void publicTemplateMetadataOnlyFromKnownProviders() throws Exception {
        loginFresh("admin", "admin");
        var a = createProject("https://example.invalid/a.git");
        a.setRulesBootstrapMarkdown("PRIVATE_PROJECT_RULE");
        projectRepository.save(a);
        var b = createProject("https://example.invalid/b.git");
        var user = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var expiry = Instant.now().plusSeconds(600);
        var k = keys.createApiKey("K", expiry, Set.of(a.getId().toString()), "issuer", user);
        var l = keys.createApiKey("L", expiry, Set.of(b.getId().toString()), "issuer", user);

        var templates = rules(k.plaintext(), "");
        assertThat(templates).isEqualTo(rules(l.plaintext(), ""));
        assertThat(templates.toString()).doesNotContain("PRIVATE_PROJECT_RULE", "template_body", "published");
        var files = Map.of("claude", "CLAUDE.md", "codex", "AGENTS.md", "qwen", "QWEN.md", "gigacode", "GIGACODE.md");
        assertThat(templates.size()).isEqualTo(files.size());
        for (var entry : files.entrySet()) {
            var result = rules(l.plaintext(), entry.getKey());
            assertThat(result.size()).isOne();
            var row = result.get(0);
            assertThat(row.path("kind").asText()).isEqualTo("template");
            assertThat(row.path("provider").asText()).isEqualTo(entry.getKey());
            assertThat(row.path("target_file").asText()).isEqualTo(entry.getValue());
            assertThat(row.path("description").asText()).isNotBlank();
            assertThat(row.path("version").isNull()).isTrue();
            assertThat(row.has("status")).isFalse();
            assertThat(row.size()).isEqualTo(5);
        }
        assertThat(rules(k.plaintext(), "../codex").size()).isZero();
        assertThat(rules(k.plaintext(), "AGENTS.md").get(0).path("provider").asText()).isEqualTo("codex");
    }
}

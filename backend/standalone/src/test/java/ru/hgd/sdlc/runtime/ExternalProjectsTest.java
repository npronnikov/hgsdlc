package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Set;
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
class ExternalProjectsTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;

    private JsonNode page(String key, String cursor, int expected) throws Exception {
        var request = get("/api/external/v1/projects").header("Authorization", "ApiKey " + key).param("limit", "1");
        if (cursor != null) request.param("cursor", cursor);
        var result = mockMvc.perform(request).andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void restrictBeforePagingAndCheckScopeAgain() throws Exception {
        loginFresh("admin", "admin");
        String a = createProject("https://example.invalid/a.git").getId().toString();
        String b = createProject("https://example.invalid/b.git").getId().toString();
        String c = createProject("https://example.invalid/c.git").getId().toString();
        var user = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var expires = Instant.now().plusSeconds(600);
        var k = keys.createApiKey("K", expires, Set.of(a, b), "issuer", user);
        var l = keys.createApiKey("L", expires, Set.of(c), "issuer", user);
        var s = keys.createApiKey("S", expires, Set.of(a, b), "issuer", ApiKeyActor.system());
        page(s.plaintext(), null, 403);
        var first = page(k.plaintext(), null, 200);
        assertThat(first.path("items").size()).isOne();
        String cursor = first.path("next_cursor").textValue();
        assertThat(cursor).isNotBlank();
        page(l.plaintext(), cursor, 400);
        page(k.plaintext(), cursor + "!", 400);
        var last = page(k.plaintext(), cursor, 200);
        assertThat(last.path("next_cursor").isNull()).isTrue();
        String firstId = first.at("/items/0/id").asText();
        assertThat(java.util.List.of(firstId, last.at("/items/0/id").asText())).containsExactlyInAnyOrder(a, b);
        assertThat(first.toString() + last).doesNotContain(c, "example.invalid", k.plaintext());
        assertThat(first.at("/items/0/allowed_actions").toString()).contains("start_run");
        keys.updateApiKeyProjects(k.key().getId(), Set.of(firstId));
        assertThat(page(k.plaintext(), cursor, 200).path("items").size()).isZero();
        keys.revokeApiKey(k.key().getId());
        page(k.plaintext(), cursor, 401);
    }
}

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
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.Role;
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

    @Test
    void sameKeyTracksRoleAndTeamOfActorInsteadOfIssuer() throws Exception {
        loginFresh("admin", "admin");
        var team = createTeam("external-" + UUID.randomUUID());
        var other = createTeam("other-" + UUID.randomUUID());
        var visible = createProject("https://example.invalid/visible.git", team.getId());
        var foreign = createProject("https://example.invalid/foreign.git", other.getId());
        var member = createTeamUser("key-" + UUID.randomUUID(), "fixture", TeamRole.TEAM_MEMBER, team.getId());
        var key = keys.createApiKey("team", Instant.now().plusSeconds(600),
                Set.of(visible.getId().toString(), foreign.getId().toString()), "admin",
                new ApiKeyActor(ApiKeyActor.Type.USER, member.getId()));
        var first = page(key.plaintext(), null, 200);
        assertThat(first.at("/items/0/id").asText()).isEqualTo(visible.getId().toString());
        assertThat(first.at("/items/0/allowed_actions").toString()).contains("start_run");
        assertThat(first.path("next_cursor").isNull()).isTrue();
        assertThat(first.at("/items/0/repositories/0").has("repo_url")).isFalse();
        for (boolean include : new boolean[]{true, false}) {
            var request = get("/api/external/v1/projects")
                    .header("Authorization", "ApiKey " + key.plaintext())
                    .param("include_repo_urls", Boolean.toString(include));
            var json = mockMvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            var data = objectMapper.readTree(json).path("data");
            var repo = data.at("/items/0/repositories/0");
            assertThat(repo.has("repo_url")).isEqualTo(include);
            if (include) {
                assertThat(repo.path("repo_url").asText()).isEqualTo("https://example.invalid/visible.git");
            }
            assertThat(data.toString()).doesNotContain("foreign.git", key.plaintext());
        }
        member.setTeamRole(TeamRole.PRODUCT_OWNER);
        member.setRole(Role.PRODUCT_OWNER);
        member.setRoles(Set.of(Role.PRODUCT_OWNER));
        userRepository.save(member);
        assertThat(page(key.plaintext(), null, 200).at("/items/0/allowed_actions").toString())
                .contains("list_runs").doesNotContain("start_run");
        member.setTeamId(other.getId());
        userRepository.save(member);
        var moved = page(key.plaintext(), null, 200);
        assertThat(moved.at("/items/0/id").asText()).isEqualTo(foreign.getId().toString());
        assertThat(moved.path("next_cursor").isNull()).isTrue();
    }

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

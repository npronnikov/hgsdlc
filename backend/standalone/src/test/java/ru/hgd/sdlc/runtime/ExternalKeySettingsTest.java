package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class ExternalKeySettingsTest extends RuntimeIntegrationTestBase {
    private static final String KEYS = "/api/settings/api-keys";
    @Autowired ApiKeyCommandUseCase commands;
    @Autowired ApiKeyQueryUseCase queries;
    @Autowired ApiKeyRepository keys;

    private String admin;
    private UUID project;
    private UUID user;

    @BeforeEach
    void setupKeys() throws Exception {
        admin = loginFresh("admin", "admin");
        project = createProject("https://example.invalid/project.git").getId();
        user = userRepository.findByUsername("admin").orElseThrow().getId();
    }

    private MockHttpServletRequestBuilder request(MockHttpServletRequestBuilder builder, Object body) throws Exception {
        return builder.header("Authorization", "Bearer " + admin)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body));
    }

    private Map<String, Object> input(String type) {
        var fields = new HashMap<String, Object>();
        fields.put("name", "fixture");
        fields.put("key_type", type);
        fields.put("expires_at", Instant.now().plusSeconds(120).toString());
        fields.put("allowed_project_ids", List.of(project));
        if ("USER".equals(type)) fields.put("actor_user_id", user);
        return fields;
    }

    private JsonNode data(MockHttpServletRequestBuilder request, int statusCode) throws Exception {
        return objectMapper.readTree(mockMvc.perform(request).andExpect(status().is(statusCode))
                .andReturn().getResponse().getContentAsByteArray()).get("data");
    }

    @Test
    void explicitActorAndOneTimeSecret() throws Exception {
        for (String type : List.of("SYSTEM", "USER")) {
            var input = input(type);
            input.put("expires_at", Instant.ofEpochSecond(Instant.now().getEpochSecond() + 120, 123_456_789).toString());
            var result = data(request(post(KEYS), input), 201);
            var key = result.path("key");
            assertThat(key.path("key_type").asText()).isEqualTo(type);
            assertThat(key.path("created_by").asText()).isEqualTo("admin");
            assertThat(key.path("actor_user_id").asText(null)).isEqualTo(type.equals("USER") ? user.toString() : null);
            var secret = result.path("api_key").asText();
            assertThat(secret).isNotBlank();
            var list = data(get(KEYS).header("Authorization", "Bearer " + admin), 200);
            assertThat(list.toString()).doesNotContain(secret, "key_hash");
            ObjectNode stored = key.deepCopy();
            stored.put("created_at", storedTimestamp(key.path("created_at")));
            stored.put("expires_at", storedTimestamp(key.path("expires_at")));
            assertThat(list).contains(stored);
            String path = KEYS + "/" + key.get("id").asText();
            UUID replacement = createProject("https://example.invalid/another.git").getId();
            var body = Map.of("allowed_project_ids", List.of(replacement));
            var changed = data(request(put(path + "/projects"), body), 200);
            assertThat(changed.path("allowed_project_ids").get(0).asText()).isEqualTo(replacement.toString());
            var revoked = data(request(post(path + "/revoke"), Map.of()), 200);
            assertThat(revoked.path("revoked_at").isTextual()).isTrue();
            assertThat(data(request(post(path + "/revoke"), Map.of()), 200).path("revoked_at").asText())
                    .isEqualTo(storedTimestamp(revoked.get("revoked_at")));
            mockMvc.perform(request(put(path + "/projects"), body)).andExpect(status().isBadRequest());
        }
    }

    // The creation and first revocation responses precede the database round trip to TIMESTAMP(6).
    private static String storedTimestamp(JsonNode value) {
        return Instant.parse(value.asText()).plusNanos(500).truncatedTo(ChronoUnit.MICROS).toString();
    }

    @Test
    void blockedActorRejectsCredentialWithoutTouchingLastUsage() throws Exception {
        var actor = createTeamUser("key-user-" + UUID.randomUUID(), "test",
                ru.hgd.sdlc.domain.auth.TeamRole.DEV, ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        var body = input("USER");
        body.put("actor_user_id", actor.getId());
        var result = data(request(post(KEYS), body), 201);
        var key = result.path("key");
        assertThat(key.path("actor_user_id").asText()).isEqualTo(actor.getId().toString());
        assertThat(key.path("created_by").asText()).isEqualTo("admin");
        actor.setEnabled(false);
        userRepository.save(actor);
        assertThat(queries.authenticateApiKey(result.get("api_key").asText())).isEmpty();
        assertThat(keys.findById(UUID.fromString(key.get("id").asText())).orElseThrow().getLastUsedAt()).isNull();
        mockMvc.perform(request(post(KEYS), body)).andExpect(status().isBadRequest());
    }

    @Test
    void reusingALoginCannotRecoverDeletedActorsKeys() throws Exception {
        String login = "reused-" + UUID.randomUUID();
        var original = createTeamUser(login, "test",
                ru.hgd.sdlc.domain.auth.TeamRole.DEV, ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        var body = input("USER");
        body.put("actor_user_id", original.getId());
        var first = data(request(post(KEYS), body), 201);
        var second = data(request(post(KEYS), body), 201);
        var system = data(request(post(KEYS), input("SYSTEM")), 201);
        var active = get("/api/external/v1/projects").header("Authorization", "ApiKey " + first.path("api_key").asText());
        mockMvc.perform(active).andExpect(status().isOk());

        userRepository.delete(original);
        var replacement = createTeamUser(login, "test",
                ru.hgd.sdlc.domain.auth.TeamRole.DEV, ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        assertThat(replacement.getId()).isNotEqualTo(original.getId());
        for (var issued : List.of(first, second)) {
            mockMvc.perform(get("/api/external/v1/projects")
                            .header("Authorization", "ApiKey " + issued.path("api_key").asText()))
                    .andExpect(status().isUnauthorized());
            var stored = keys.findById(UUID.fromString(issued.at("/key/id").asText())).orElseThrow();
            assertThat(stored.getActorUserId()).isEqualTo(original.getId());
        }
        assertThat(queries.authenticateApiKey(system.path("api_key").asText())).isPresent();
    }

    @Test
    void nonManagerCannotIssueKeysForEitherActor() throws Exception {
        admin = loginAsTestUser();
        for (String type : List.of("SYSTEM", "USER")) {
            mockMvc.perform(request(post(KEYS), input(type))).andExpect(status().isForbidden());
        }
    }

    @Test
    void projectUpdateAndUsageCannotRestoreRevokedKey() throws Exception {
        var issued = commands.createApiKey("concurrent", Instant.now().plusSeconds(120),
                Set.of(project.toString()), "admin", ApiKeyActor.system());
        UUID id = issued.key().getId();
        var replacement = createProject("https://example.invalid/replacement.git").getId().toString();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var edit = pool.submit(() -> {
                start.await();
                try {
                    commands.updateApiKeyProjects(id, Set.of(replacement));
                } catch (ValidationException e) {
                    assertThat(e.getMessage()).contains("revoked");
                }
                return null;
            });
            var revoke = pool.submit(() -> {
                start.await();
                return commands.revokeApiKey(id);
            });
            var auth = pool.submit(() -> {
                start.await();
                return queries.authenticateApiKey(issued.plaintext());
            });
            start.countDown();
            edit.get(10, TimeUnit.SECONDS);
            revoke.get(10, TimeUnit.SECONDS);
            auth.get(10, TimeUnit.SECONDS);
        }
        var result = keys.findById(id).orElseThrow();
        assertThat(result.getRevokedAt()).isNotNull();
        assertThat(result.getKeyType()).isEqualTo(ApiKeyActor.Type.SYSTEM);
        assertThat(queries.authenticateApiKey(issued.plaintext())).isEmpty();
    }

    @Test
    void rejectMissingTypeInvalidActorScopeAndExpiry() throws Exception {
        for (var field : List.of("key_type", "actor_user_id", "expires_at", "name", "allowed_project_ids")) {
            var body = input("USER");
            body.remove(field);
            mockMvc.perform(request(post(KEYS), body)).andExpect(status().isBadRequest());
        }
        for (var field : List.of("permissions", "grants", "catalog_read", "actor_user_id")) {
            var body = input("SYSTEM");
            body.put(field, user);
            mockMvc.perform(request(post(KEYS), body)).andExpect(status().isBadRequest());
        }
        for (var ids : List.of(List.of(project, project), List.of(UUID.randomUUID()), List.of())) {
            var body = input("USER");
            body.put("allowed_project_ids", ids);
            mockMvc.perform(request(post(KEYS), body)).andExpect(status().isBadRequest());
        }
        var body = input("USER");
        body.put("actor_user_id", UUID.randomUUID());
        mockMvc.perform(request(post(KEYS), body)).andExpect(status().isBadRequest());
        var expired = input("SYSTEM");
        expired.put("expires_at", Instant.EPOCH.toString());
        mockMvc.perform(request(post(KEYS), expired)).andExpect(status().isBadRequest());
    }
}

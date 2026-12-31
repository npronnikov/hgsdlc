package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalRunEventsTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired AuditTxService audit;

    private UUID project;
    private UUID otherProject;
    private String userKey;
    private String systemKey;
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");
    private static final String PRIVATE = "fixture-hidden";

    @BeforeEach
    void configureKeys() throws Exception {
        loginFresh("admin", "admin");
        project = createProject("https://example.invalid/a.git").getId();
        otherProject = createProject("https://example.invalid/c.git").getId();
        var actor = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var expires = Instant.now().plusSeconds(600);
        var projects = Set.of(project.toString());
        userKey = keys.createApiKey("K", expires, projects, "issuer", actor).plaintext();
        systemKey = keys.createApiKey("S", expires, projects, "issuer", ApiKeyActor.system()).plaintext();
    }

    private UUID run(UUID projectId, String author, Instant when, RunStatus state) {
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch("main").flowCanonicalName("read-flow@test").flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT").status(state).currentNodeId("build")
                .featureRequest(PRIVATE).createdBy(author).createdAt(when).build()).getId();
    }

    private JsonNode read(String key, String route, int expected, String... params) throws Exception {
        var request = get("/api/external/v1/" + route).header("Authorization", "ApiKey " + key);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        var result = mockMvc.perform(request).andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void snapshotKeepsTiesAndDoesNotExposeRawPayloads() throws Exception {
        var id = run(project, "admin", CREATED, RunStatus.RUNNING);
        String route = "runs/" + id + "/events";
        read(systemKey, route, 403);
        read(userKey, "runs/" + run(otherProject, "admin", CREATED, RunStatus.RUNNING) + "/events", 404);
        assertThat(read(userKey, route, 200).path("items").size()).isZero();
        var ids = new java.util.HashSet<String>();
        for (String type : java.util.List.of("failure", "retry", "gate_opened")) {
            var event = audit.appendAudit(id, null, null, type, ActorType.HUMAN, "reader",
                    java.util.Map.of("env", PRIVATE, "rendered_prompt", PRIVATE, "token", PRIVATE,
                            "callback_url", PRIVATE, "status", "FAILED", "error_code", "NODE_FAILED"));
            ids.add(event.getId().toString());
        }
        jdbcTemplate.update("UPDATE audit_events SET event_time = ? WHERE run_id = ?", CREATED, id);
        var page = read(userKey, route, 200, "limit", "1");
        audit.appendAudit(id, null, null, "late", ActorType.SYSTEM, "system", java.util.Map.of());
        for (int i = 0; i < 3; i++) {
            assertThat(page.path("items").size()).isOne();
            assertThat(page.toString()).doesNotContain(PRIVATE, "payload_json");
            var item = page.at("/items/0");
            assertThat(ids.remove(item.path("event_id").asText())).isTrue();
            assertThat(item.path("error_code").asText()).isEqualTo("NODE_FAILED");
            if (i < 2) {
                String cursor = page.path("next_cursor").asText();
                read(userKey, route, 400, "cursor", cursor + "!");
                page = read(userKey, route, 200, "cursor", cursor, "limit", "1");
            }
        }
        assertThat(page.path("next_cursor").isNull()).isTrue();
        assertThat(ids).isEmpty();
    }
}

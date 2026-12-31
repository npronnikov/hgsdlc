package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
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
class ExternalCatalogTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;

    @Autowired SkillRepository skills;
    @Autowired SubagentRepository subagents;

    private JsonNode list(String key, String path, String search, int code) throws Exception {
        var request = get("/api/external/v1/" + path).header("Authorization", "ApiKey " + key)
                .param("search", search);
        var result = mockMvc.perform(request).andExpect(status().is(code)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void globalPublicCatalogNeedsAnAccessibleProjectButNeverTakesAProjectFilter() throws Exception {
        loginFresh("admin", "admin");
        String a = createProject("https://example.invalid/a.git").getId().toString();
        String b = createProject("https://example.invalid/b.git").getId().toString();
        var user = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var expiry = Instant.now().plusSeconds(600);
        var k = keys.createApiKey("K", expiry, Set.of(a), "issuer", user);
        var l = keys.createApiKey("L", expiry, Set.of(b), "issuer", user);
        var system = keys.createApiKey("S", expiry, Set.of(a), "issuer", ApiKeyActor.system());
        var denied = keys.createApiKey("closed", expiry, Set.of(UUID.randomUUID().toString()), "issuer", user);
        String id = "catalog-" + UUID.randomUUID().toString().substring(0, 8);
        String yaml = """
                start_node_id: finish
                nodes:
                  - id: finish
                    type: terminal
                    title: PRIVATE_CONTENT
                """;
        createPublishedFlow(id, yaml, "finish");
        createDraftFlow(id + "-draft", yaml, "finish", PublicationStatus.DRAFT);
        var retired = createPublishedFlow(id + "-retired", yaml, "finish");
        retired.setLifecycleStatus(FlowLifecycleStatus.RETIRED);
        flowVersionRepository.save(retired);
        skills.save(SkillVersion.builder().id(UUID.randomUUID()).skillId(id).canonicalName(id + "@1.0")
                .name(id).description("fixture").codingAgent(SkillProvider.CODEX).skillKind("analysis")
                .version("1.0").status(SkillStatus.PUBLISHED).publicationStatus(PublicationStatus.PUBLISHED)
                .tags(List.of("test")).teamCode("qa").platformCode("BACK").scope("organization")
                .skillMarkdown("PRIVATE_CONTENT").savedAt(Instant.now()).savedBy("tester").build());
        subagents.save(SubagentVersion.builder().id(UUID.randomUUID()).subagentId(id).canonicalName(id + "@1.0")
                .name(id).description("fixture").codingAgent(SubagentProvider.CODEX)
                .version("1.0").status(SubagentStatus.PUBLISHED).publicationStatus(PublicationStatus.PUBLISHED)
                .tags(List.of("test")).teamCode("qa").platformCode("BACK").scope("organization")
                .definitionContent("PRIVATE_CONTENT").savedAt(Instant.now()).savedBy("tester").build());

        for (String route : List.of("flows", "skills", "subagents")) {
            var page = list(k.plaintext(), route, id, 200);
            assertThat(page).isEqualTo(list(l.plaintext(), route, id, 200));
            assertThat(page.path("items").size()).isOne();
            assertThat(page.toString()).doesNotContain("PRIVATE_CONTENT", "draft", "retired");
            var item = page.at("/items/0");
            String field = route.equals("flows") ? "flow_canonical_name" : "canonical_name";
            assertThat(item.path(field).asText()).isEqualTo(id + "@1.0");
            assertThat(item.path("title").asText()).isEqualTo(id);
            assertThat(item.path("description").asText()).isNotBlank();
            assertThat(item.path("version").asText()).isEqualTo("1.0");
            assertThat(item.path("status").asText()).isEqualTo("published");
            assertThat(item.path("tags").get(0).asText()).isNotBlank();
            if (route.equals("flows")) assertThat(item.path("multirepository").isBoolean()).isTrue();
            list(k.plaintext(), route + "?project_id=" + a, id, 400);
            list(denied.plaintext(), route, id, 403);
        }
        for (String route : List.of("flows", "skills", "subagents", "rules")) {
            list(system.plaintext(), route, id, 403);
        }
    }
}

package ru.hgd.sdlc.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class SkillControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void listAndQueryReturnEnvelope() throws Exception {
        String token = loginAndGetToken();

        mockMvc.perform(get("/api/skills")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        mockMvc.perform(get("/api/skills/query")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.has_more").isBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null file", "long file path", "long name", "large file", "invalid frontmatter"})
    void invalidSkillSaveReturnsReadableValidationError(String invalidInput) throws Exception {
        String token = loginAndGetToken();
        String skillId = "skill-ctrl-" + UUID.randomUUID();
        var body = objectMapper.createObjectNode()
                .put("skill_id", skillId)
                .put("name", "Demo skill")
                .put("description", "Demo skill description")
                .put("resource_version", 0)
                .put("coding_agent", "codex")
                .put("team_code", "qa")
                .put("platform_code", "BACK")
                .put("scope", "organization");
        var files = body.putArray("files");
        files.addObject().put("path", "SKILL.md").put("text_content", "Demo");
        String reason = switch (invalidInput) {
            case "null file" -> {
                files.addNull();
                yield "file item is required";
            }
            case "long file path" -> {
                files.addObject().put("path", "x".repeat(1025));
                yield "file path must be at most 1024 characters";
            }
            case "long name" -> {
                body.put("name", "x".repeat(256));
                yield "name must be at most 255 characters";
            }
            case "large file" -> {
                files.addObject().put("path", "scripts/проверка.sh")
                        .put("text_content", "я".repeat(150 * 1024 + 1));
                yield "file too large: scripts/проверка.sh (max 300 KiB)";
            }
            case "invalid frontmatter" -> {
                files.removeAll().addObject().put("path", "SKILL.md")
                        .put("text_content", "---\nname: Demo\n# comment\n@private-token-value\n---\n");
                body.put("publish", true);
                yield "Failed to parse frontmatter YAML: line 4, column 1";
            }
            default -> throw new AssertionError(invalidInput);
        };

        mockMvc.perform(post("/api/skills/{skillId}/save", skillId)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value(reason));
    }

    private String loginAndGetToken() throws Exception {
        String loginPayload = objectMapper.writeValueAsString(new LoginPayload("test", "test"));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    private record LoginPayload(String username, String password) {
    }
}

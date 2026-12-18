package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class McpSettingsPersistenceTest {
    @Autowired
    private McpSettingsService service;

    @Autowired
    private McpServerSecretRepository secretRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM mcp_server_secrets");
        jdbcTemplate.execute("DELETE FROM mcp_server_settings");
    }

    @Test
    void rotatingSecretCreatesNewVersionAndPreservesPreviousVersion() throws Exception {
        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("first-secret")
        ), actor());
        UUID originalSecretId = secretId(created);

        McpServerSettingRecord updated = service.update(created.id(), new UpdateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("second-secret"),
                created.resourceVersion()
        ), actor());
        UUID rotatedSecretId = secretId(updated);

        Assertions.assertNotEquals(originalSecretId, rotatedSecretId);
        Assertions.assertEquals(
                "first-secret",
                secretRepository.findById(originalSecretId).orElseThrow().getSecretValue()
        );
        Assertions.assertEquals(
                "second-secret",
                secretRepository.findById(rotatedSecretId).orElseThrow().getSecretValue()
        );
        Assertions.assertEquals(2, secretRepository.findByServerId(created.id()).size());
    }

    private JsonNode configWithToken(String value) throws Exception {
        return objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    { "name": "GITHUB_TOKEN", "value": { "kind": "SECRET", "value": "%s" } }
                  ]
                }
                """.formatted(value));
    }

    private UUID secretId(McpServerSettingRecord record) {
        return UUID.fromString(record.config()
                .path("environment")
                .get(0)
                .path("value")
                .path("secret_id")
                .asText());
    }

    private User actor() {
        User user = new User();
        user.setUsername("tester");
        return user;
    }
}

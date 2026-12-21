package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Версия схемы — у каждой строки своя: список и выгрузка отдают версию, которой строка записана,
 * а не ту, с которой работает данный экземпляр. Запись другой версии приходит из топика.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivitySchemaVersionIntegrationTest {

    private static final String FROM_NEWER_CONTRACT = "auth.login_from_newer_contract";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JdbcUserActivityStore store;

    @BeforeEach
    void clearJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
    }

    @Test
    void listAndExportReportTheSchemaVersionOfEachRow() throws Exception {
        String admin = login();
        // запись, прочитанная из топика: её написал экземпляр с контрактом седьмой версии
        store.append(List.of(contract(7, FROM_NEWER_CONTRACT), contract(1, "auth.login_from_topic")));

        String list = mockMvc.perform(get("/api/user-activity?types=LOGIN").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode items = objectMapper.readTree(list).path("data").path("items");
        assertThat(items).hasSize(3);
        assertThat(row(items, FROM_NEWER_CONTRACT).path("schema_version").asInt()).isEqualTo(7);
        assertThat(row(items, "auth.login_from_topic").path("schema_version").asInt()).isEqualTo(1);
        // строка, записанная этим экземпляром по настоящему запросу, — с версией его контракта
        assertThat(row(items, "auth.login").path("schema_version").asInt()).isEqualTo(UserActivityEvent.SCHEMA_VERSION);

        String csv = mockMvc.perform(get("/api/user-activity/export?types=LOGIN")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<String> lines = csv.lines().skip(1).toList();
        assertThat(lines).hasSize(3);
        assertThat(lines.stream().filter(line -> line.contains(FROM_NEWER_CONTRACT))).singleElement()
                .satisfies(line -> assertThat(line).endsWith(";7"));
        assertThat(lines.stream().filter(line -> !line.contains(FROM_NEWER_CONTRACT)).toList())
                .allSatisfy(line -> assertThat(line).endsWith(";1"));
    }

    private static JsonNode row(JsonNode items, String action) {
        for (JsonNode item : items) {
            if (action.equals(item.path("action").asText())) {
                return item;
            }
        }
        throw new AssertionError("row not found: " + action);
    }

    private String login() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private static UserActivityEvent contract(int schemaVersion, String action) {
        return new UserActivityEvent(schemaVersion, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"), "alice",
                "Alice", "LOGIN", action, "auth_session", "s-1", null, null, "SUCCESS", null, null, null, null, null,
                null, null, null, false, 1, null, null, null, null, null);
    }
}

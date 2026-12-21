package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Обнаружение изменения строки журнала — глазами внешнего проверяющего: вход по HTTP, правка
 * строки в базе, запрос проверки. Составляет основу доказательства: до появления цепочки
 * изменённая строка ничем не отличалась от подлинной, и маршрута проверки не было.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalIntegrityDetectionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void rowChangedInTheDatabaseIsSeenByTheIntegrityCheck() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String admin = objectMapper.readTree(body).path("data").path("token").asText();
        long loginSeq = jdbcTemplate.queryForObject(
                "SELECT max(seq) FROM user_activity_events WHERE action = 'auth.login' AND user_id = 'admin'", Long.class);
        jdbcTemplate.update("UPDATE user_activity_events SET user_id = 'mallory', result = 'DENIED' WHERE seq = ?", loginSeq);

        // изменённая строка отдаётся API как подлинная — увидеть подмену может только сверка
        String tampered = mockMvc.perform(get("/api/user-activity?types=LOGIN").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(tampered).contains("mallory");

        String report = mockMvc.perform(get("/api/user-activity/integrity").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode integrity = objectMapper.readTree(report).path("data");
        assertThat(integrity.path("applicable").asBoolean()).isTrue();
        assertThat(integrity.path("intact").asBoolean()).isFalse();
        // изменённая строка есть в отчёте; первой может стоять и другая проблема — например, разрыв связи
        // там, где строки журнала удалили мимо очистки (так делают другие тесты этого контекста)
        List<Long> modified = new ArrayList<>();
        for (JsonNode problem : integrity.path("problems")) {
            if ("modified".equals(problem.path("kind").asText())) {
                modified.add(problem.path("seq").asLong());
            }
        }
        assertThat(modified).contains(loginSeq);
    }
}

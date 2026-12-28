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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Адрес клиента за доверенным обратным прокси ({@code user-audit.trusted-proxies}):
 * событие в журнале получает крайний правый адрес X-Forwarded-For, а не адрес прокси.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class,
        properties = "user-audit.trusted-proxies=127.0.0.1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivityTrustedProxyIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
    }

    @Test
    void clientAddressBehindTrustedProxyIsTheRightmostForwardedEntry() throws Exception {
        String token = login("Forwarded/1", "203.0.113.7, 198.51.100.9");
        login("Garbage/1", "unknown");
        login("NoHeader/1", null);
        List<JsonNode> logins = awaitAdminLogins(4);

        assertThat(ipsOf(logins, "Forwarded/1")).containsExactly("198.51.100.9");
        // некорректный или отсутствующий заголовок — адрес самого прокси
        assertThat(ipsOf(logins, "Garbage/1")).containsExactly("127.0.0.1");
        assertThat(ipsOf(logins, "NoHeader/1")).containsExactly("127.0.0.1");
    }

    private String login(String userAgent, String forwardedFor) throws Exception {
        var request = post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", userAgent)
                .content(LOGIN_BODY.formatted("admin", "admin"));
        if (forwardedFor != null) {
            request = request.header("X-Forwarded-For", forwardedFor);
        }
        String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    /** Вход администратора сам попадает в журнал, поэтому событий на одно больше, чем проверок. Адрес и User-Agent видит только аудитор. */
    private List<JsonNode> awaitAdminLogins(int expected) throws Exception {
        String token = login("Token/1", null);
        String reader = auditorToken();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<JsonNode> items = new ArrayList<>();
            list(reader).forEach(items::add);
            if (items.size() >= expected) {
                return items;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("expected at least " + expected + " LOGIN events for admin");
    }

    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> {
            try {
                MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                                .content(LOGIN_BODY.formatted(JournalAuditor.USERNAME, JournalAuditor.PASSWORD)))
                        .andExpect(status().isOk()).andReturn();
                return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    private JsonNode list(String token) throws Exception {
        ResultActions actions = mockMvc.perform(get("/api/user-activity")
                .header("Authorization", "Bearer " + token)
                .param("user", "admin").param("types", "LOGIN"));
        actions.andExpect(status().isOk());
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString())
                .path("data").path("items");
    }

    private static List<String> ipsOf(List<JsonNode> logins, String userAgent) {
        return logins.stream()
                .filter(event -> userAgent.equals(event.path("user_agent").asText()))
                .map(event -> event.path("ip").asText())
                .toList();
    }
}

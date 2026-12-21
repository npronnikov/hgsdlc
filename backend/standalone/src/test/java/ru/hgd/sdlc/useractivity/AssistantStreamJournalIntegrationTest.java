package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Потоковый ход ассистента отвечает 200 всегда; исход хода клиент узнаёт из терминальной строки
 * NDJSON. Журнал записывает тот же исход, что увидел клиент.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AssistantStreamJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void streamRejectedByValidationIsJournaledAsAFailureWithTheClientsError() throws Exception {
        String token = login("admin", "admin");
        String conversationId = createConversation(token);

        JsonNode error = stream(token, conversationId, "{\"message\":\"   \"}");

        assertThat(error.path("type").asText()).isEqualTo("error");
        assertThat(error.path("code").asText()).isEqualTo("validation_error");
        UserActivityEventEntity event = awaitRequestEvent();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isEqualTo(error.path("code").asText());
        assertThat(event.getErrorMessage()).isEqualTo(error.path("message").asText());
        assertThat(event.getDetailsJson()).contains("\"stream\":true").doesNotContain("   ");
    }

    @Test
    void agentFailureInsideTheStreamIsJournaledAsAFailureWithTheClientsError() throws Exception {
        String token = login("admin", "admin");
        String conversationId = createConversation(token);

        // в тестовом профиле агент не запускается: ход заканчивается ошибкой агента внутри потока
        JsonNode error = stream(token, conversationId, "{\"message\":\"hello\"}");

        assertThat(error.path("type").asText()).isEqualTo("error");
        assertThat(error.path("code").asText()).isNotBlank().isNotEqualTo("validation_error");
        UserActivityEventEntity event = awaitRequestEvent();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isEqualTo(error.path("code").asText());
        assertThat(event.getErrorMessage()).isEqualTo(error.path("message").asText());
    }

    @Test
    void requestIsJournaledWithoutTheConversationTitleAndTheContextKey() throws Exception {
        String token = login("admin", "admin");
        String title = "pw=canary-title-value budget draft";
        String contextKey = "canary-context-key";
        String conversationId = createConversation(token, contextKey);
        mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/rename")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", title))))
                .andExpect(status().isOk());

        stream(token, conversationId, "{\"message\":\"hello\"}");
        mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andReturn();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> requests = List.of();
        while (requests.size() < 2 && System.nanoTime() < deadline) {
            requests = eventsOf(UserActivityType.ASSISTANT_REQUEST).stream()
                    .filter(event -> "assistant.request".equals(event.getAction())).toList();
            Thread.sleep(50);
        }
        assertThat(requests).hasSize(2);
        assertThat(requests.stream().map(event -> details(event).path("stream").asBoolean()))
                .containsExactlyInAnyOrder(true, false);
        for (UserActivityEventEntity event : requests) {
            // беседу называет родовое слово, а не введённый пользователем заголовок; ключ контекста — размером
            assertThat(event.getEntityTitleSnapshot()).isEqualTo("conversation");
            assertThat(event.getEntityId()).isEqualTo(conversationId);
            assertThat(details(event).path("context_key_chars").asInt()).isEqualTo(contextKey.length());
            assertThat(details(event).has("context_key")).isFalse();
            assertThat(event.getDetailsJson()).doesNotContain(contextKey);
            assertThat(event.getDetailsJson()).doesNotContain("canary-title-value");
        }
    }

    // ---------- helpers ----------

    /** Открывает поток, дожидается терминальной строки и возвращает её. */
    private JsonNode stream(String token, String conversationId, String body) throws Exception {
        MvcResult opened = mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/chat/stream")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(request().asyncStarted()).andReturn();
        MvcResult finished = mockMvc.perform(asyncDispatch(opened)).andExpect(status().isOk()).andReturn();
        String stream = finished.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = stream.split("\n");
        return objectMapper.readTree(lines[lines.length - 1]);
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String createConversation(String token) throws Exception {
        return createConversation(token, "overview");
    }

    private String createConversation(String token, String contextKey) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("context_key", contextKey))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asText();
    }

    private static JsonNode details(UserActivityEventEntity event) {
        try {
            return OBJECT_MAPPER.readTree(event.getDetailsJson());
        } catch (JsonProcessingException unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity awaitRequestEvent() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.ASSISTANT_REQUEST)) {
                if ("assistant.request".equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no assistant.request event within " + AWAIT_TIMEOUT_SECONDS + "s");
        return null;
    }
}

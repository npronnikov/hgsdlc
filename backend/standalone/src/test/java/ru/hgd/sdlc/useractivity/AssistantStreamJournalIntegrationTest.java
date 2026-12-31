package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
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

    @SpyBean
    private AcpProcessSettings agentSettings;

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
    private AssistantChatMessageRepository messages;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void resetJournal() {
        // Ошибка запуска должна воспроизводиться и на машине с установленным агентом.
        doReturn("exit 1").when(agentSettings).getRuntimeAgentLaunchCommand(anyString());
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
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
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getDetailsJson()).contains("\"stream\":true").doesNotContain("   ");
    }

    @Test
    void agentFailureInsideTheStreamIsJournaledAsAFailureWithTheClientsError() throws Exception {
        String token = login("admin", "admin");
        String conversationId = createConversation(token);

        JsonNode error = stream(token, conversationId, "{\"message\":\"hello\"}");

        assertThat(error.path("type").asText()).isEqualTo("error");
        assertThat(error.path("code").asText()).isNotBlank().isNotEqualTo("validation_error");
        UserActivityEventEntity event = awaitRequestEvent();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isEqualTo(error.path("code").asText());
        assertThat(event.getErrorMessage()).isNull();
    }

    @Test
    void requestIsJournaledWithoutTheConversationTitleAndTheQuestion() throws Exception {
        String token = login("admin", "admin");
        String title = "pw=canary-title-value budget draft";
        String conversationId = createConversation(token, "screen:OVERVIEW");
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
            // беседу называет родовое слово, а не введённый пользователем заголовок
            assertThat(event.getEntityTitleSnapshot()).isEqualTo("conversation");
            assertThat(event.getEntityId()).isEqualTo(conversationId);
            // событие несёт только параметр потока: ключ контекста беседы и текст вопроса журнал не читает
            JsonNode details = details(event);
            assertThat(details.has("context_key")).isFalse();
            assertThat(details.has("context_type")).isFalse();
            assertThat(event.getDetailsJson()).doesNotContain("OVERVIEW");
            assertThat(event.getDetailsJson()).doesNotContain("canary-title-value").doesNotContain("\"hello\"");
        }
    }

    /** Ход с экрана: экран и объекты вопроса — в событии; текст вопроса, изменения, режим интерфейса и модель — нет. */
    @Test
    void requestCarriesTheScreenAndTheObjectsButNotTheMessageTheModeOrTheModel() throws Exception {
        String token = login("admin", "admin");
        String conversationId = createConversation(token, "screen:RUN_CONSOLE");

        JsonNode error = stream(token, conversationId, objectMapper.writeValueAsString(Map.of(
                "message", "canary question text",
                "ui", Map.of("screen", "RUN_CONSOLE", "mode", "view"),
                "entity_ids", List.of(Map.of("type", "FLOW", "id", "feature-to-pr")),
                "changes", List.of(Map.of("currentYaml", "canary-yaml-content")),
                "model", "model-x")));

        assertThat(error.path("type").asText()).isEqualTo("error");
        UserActivityEventEntity event = awaitRequestEvent();
        JsonNode details = details(event);
        assertThat(details.path("screen").asText()).isEqualTo("RUN_CONSOLE");
        assertThat(details.path("entity_types").toString()).contains("FLOW");
        assertThat(details.path("entity_ids").toString()).contains("FLOW:feature-to-pr");
        assertThat(details.path("message_chars").asInt()).isEqualTo("canary question text".length());
        assertThat(details.path("changes_number").asInt()).isEqualTo(1);
        // режим интерфейса и модель — содержимое вопроса, а не факт: журнал их не читает
        assertThat(details.has("ui_mode")).isFalse();
        assertThat(details.has("model")).isFalse();
        assertThat(event.getDetailsJson()).doesNotContain("canary question text").doesNotContain("canary-yaml-content")
                .doesNotContain("model-x").doesNotContain("\"view\"");
    }

    // ---------- повтор хода с тем же ключом ----------

    /**
     * Ход ассистента идемпотентный совет не помечает: и повторенный вопрос (ответ взят из истории
     * беседы, нового хода нет — в потоке и без него), и ход, который действительно выполняется,
     * остаются строками журнала.
     */
    @Test
    void repeatedTurnIsJournaledAsAnOrdinaryRequest() throws Exception {
        String token = login("admin", "admin");
        UUID conversation = UUID.fromString(createConversation(token));
        String key = UUID.randomUUID().toString();
        storedTurn(conversation, key, false);

        MvcResult replayed = mockMvc.perform(chat(token, conversation.toString(), key, "{\"message\":\"same question\"}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(replayed.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("reply").asText()).isEqualTo("stored answer");
        // повтор в потоке: те же сохранённые строки
        JsonNode terminal = stream(token, conversation.toString(), "{\"message\":\"same question\"}", key);
        assertThat(terminal.path("type").asText()).isNotEqualTo("error");

        // Три обращения — три строки, ошибкой запуска заканчивается только ход под новым ключом.
        mockMvc.perform(chat(token, conversation.toString(), UUID.randomUUID().toString(), "{\"message\":\"hello\"}"))
                .andReturn();
        awaitRequestEvent();
        Thread.sleep(500);
        assertThat(requests()).hasSize(3)
                .extracting(event -> event.getResult().name()).containsExactlyInAnyOrder("SUCCESS", "SUCCESS", "FAILURE");
    }

    /** Ход, закончившийся ошибкой, не считается выполненным: с тем же ключом он выполняется заново и записывается. */
    @Test
    void turnWhoseStoredReplyWasAnErrorIsRunAgainAndJournaled() throws Exception {
        String token = login("admin", "admin");
        UUID conversation = UUID.fromString(createConversation(token));
        String key = UUID.randomUUID().toString();
        storedTurn(conversation, key, true);

        mockMvc.perform(chat(token, conversation.toString(), key, "{\"message\":\"retry after error\"}")).andReturn();

        UserActivityEventEntity event = awaitRequestEvent();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getDetailsJson()).doesNotContain("retry after error").doesNotContain("stored answer");
    }

    // ---------- helpers ----------

    private MockHttpServletRequestBuilder chat(String token, String conversationId, String key, String body) {
        return post("/api/assistant/conversations/" + conversationId + "/chat")
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Сохранённый ход — как его оставляет исполнитель: вопрос с ключом и ответ на него (успешный или с отметкой ошибки). */
    private void storedTurn(UUID conversation, String key, boolean failed) {
        String turn = UUID.randomUUID().toString();
        Instant now = Instant.now();
        messages.save(AssistantChatMessageEntity.builder().id(UUID.randomUUID()).conversationId(conversation)
                .role("user").content("first question").idempotencyKey(key).turnId(turn).createdAt(now).build());
        messages.save(AssistantChatMessageEntity.builder().id(UUID.randomUUID()).conversationId(conversation)
                .role("agent").content("stored answer").errorFlag(failed).turnId(turn).createdAt(now.plusMillis(1)).build());
    }

    /** Открывает поток, дожидается терминальной строки и возвращает её. */
    private JsonNode stream(String token, String conversationId, String body) throws Exception {
        return stream(token, conversationId, body, null);
    }

    private JsonNode stream(String token, String conversationId, String body, String idempotencyKey) throws Exception {
        MockHttpServletRequestBuilder requestBuilder = post("/api/assistant/conversations/" + conversationId + "/chat/stream")
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body);
        if (idempotencyKey != null) {
            requestBuilder.header("Idempotency-Key", idempotencyKey);
        }
        MvcResult opened = mockMvc.perform(requestBuilder).andExpect(request().asyncStarted()).andReturn();
        // первая (потоковая) диспетчеризация должна закончить запись в ответ до второй: иначе обе пишут заголовки в один ответ
        opened.getAsyncResult(30_000L);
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

    private List<UserActivityEventEntity> requests() {
        return eventsOf(UserActivityType.ASSISTANT_REQUEST).stream()
                .filter(event -> "assistant.request".equals(event.getAction())).toList();
    }

    private UserActivityEventEntity awaitRequestEvent() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (!requests().isEmpty()) {
                return requests().getFirst();
            }
            Thread.sleep(50);
        }
        fail("no assistant.request event within " + AWAIT_TIMEOUT_SECONDS + "s");
        return null;
    }
}

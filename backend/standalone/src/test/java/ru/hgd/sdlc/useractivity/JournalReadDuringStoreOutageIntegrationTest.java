package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Отказ хранилища не должен закрывать сам журнал: сводка и выгрузка отвечают 200 и показывают,
 * сколько событий ждёт хранилища, а обращение к журналу дописывается, когда запись
 * снова принимается.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FaultyJournalStore.Configuration.class)
class JournalReadDuringStoreOutageIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";
    private static final long AWAIT_TIMEOUT_SECONDS = 20;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityRepository activityRepository;

    @Autowired
    private FaultyJournalStore store;
    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private AsyncTaskExecutor applicationTaskExecutor;
    /** Потоковые ответы: тело пишет нить, запущенная после выхода нити запроса из цепочки фильтров. */
    private StreamingResponses streaming;

    @BeforeEach
    void streamingResponses() {
        streaming = StreamingResponses.install(handlerAdapter, applicationTaskExecutor);
    }


    @AfterEach
    void storeAcceptsEventsAgain() {
        store.acceptEverything();
    }

    @Test
    void summaryAndExportAnswerWhileTheStoreRejectsJournalWrites() throws Exception {
            assertSummaryAndExportAnswerWhileTheStoreRejectsJournalWrites();
    }

    private void assertSummaryAndExportAnswerWhileTheStoreRejectsJournalWrites() throws Exception {
        String token = adminToken();
        store.rejectEverything();

        // восемь действий пользователя ожидают хранилища
        for (int i = 0; i < 8; i++) {
            createConversation(token);
        }
        awaitDeliveryFailing();
        long waiting = writer.pendingCount();
        assertThat(waiting).isGreaterThanOrEqualTo(8);

        MvcResult summary = mockMvc.perform(get("/api/user-activity/summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode cards = objectMapper.readTree(summary.getResponse().getContentAsString()).path("data");
        // карточки страницы показывают ожидание записи, а не прочерки
        assertThat(cards.get("pending_writes").asLong()).isGreaterThanOrEqualTo(waiting);
        assertThat(cards.get("failed_writes").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(cards.get("lost_writes").asLong()).isZero();

        // выгрузка потоковая: событие о ней ставится в очередь после последней строки
        MvcResult opened = streaming.open(mockMvc, get("/api/user-activity/export").header("Authorization", "Bearer " + token),
                status().isOk(), content().contentTypeCompatibleWith("text/csv"));
        streaming.write(mockMvc, opened);
        long expected = waiting + 2;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (writer.pendingCount() < expected && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        // чтение сводки и выгрузки записано в очередь записи
        assertThat(writer.pendingCount()).isEqualTo(expected);

        // хранилище снова принимает события: обращения к журналу и ждавшие изменения дописаны
        store.acceptEverything();
        JournalProbe.enqueue(writer);
        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.summary", 1);
        awaitEvent(UserActivityType.EXPORT, "user_activity.export.csv", 1);
        awaitEvent(UserActivityType.USER_MUTATION, "assistant.conversations.create", 8);
        assertThat(eventsOf(UserActivityType.JOURNAL_ACCESSED)).extracting(UserActivityEventEntity::getUserId)
                .containsOnly("admin");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY)).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private void createConversation(String token) throws Exception {
        mockMvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"context_key\":\"overview\"}"))
                .andExpect(status().isOk());
    }

    /** Хранилище уже отвергло первую попытку записи: счётчик «не записано с первого раза» заполнен. */
    private void awaitDeliveryFailing() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!writer.deliveryFailing()) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not attempt the queued events");
            }
            Thread.sleep(20);
        }
    }

    private void awaitEvent(UserActivityType type, String action, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).stream().filter(event -> action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }
}

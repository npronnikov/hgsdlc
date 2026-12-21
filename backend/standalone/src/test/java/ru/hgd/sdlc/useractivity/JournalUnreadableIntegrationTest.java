package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Журнал не читается (таблица недоступна): страница должна узнать, сколько событий ждёт хранилища.
 * Сводка отвечает 200 со счётчиками записи и признаком неизвестных счётчиков, список, выгрузка и
 * сверка — отказом 503 с кодом журнала, а не внутренней ошибкой.
 */
@ExtendWith(OutputCaptureExtension.class)
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalUnreadableIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";
    private static final String UNREADABLE = "Table \"USER_ACTIVITY_EVENTS\" not found";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserActivityWriter writer;

    @SpyBean
    private UserActivityRepository activityRepository;
    @SpyBean
    private JdbcUserActivityChain chain;

    @AfterEach
    void journalReadsAgain() {
        reset(activityRepository);
        reset(chain);
    }

    @Test
    void summaryDegradesWhileListExportAndIntegrityAnswer503WithTheJournalCode(CapturedOutput output) throws Exception {
        String token = adminToken();
        doThrow(new InvalidDataAccessResourceUsageException(UNREADABLE)).when(activityRepository).countEvents(any());
        doThrow(new InvalidDataAccessResourceUsageException(UNREADABLE)).when(activityRepository).findEvents(any(), anyInt());
        doThrow(new InvalidDataAccessResourceUsageException(UNREADABLE)).when(chain).verify();

        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
        // счётчики неизвестны — это сказано явно, нулями не прикидывается, а сами поля отсутствуют
        assertThat(summary.path("counts_available").asBoolean()).isFalse();
        assertThat(summary.has("total_24h")).isFalse();
        assertThat(summary.has("failed_logins_24h")).isFalse();
        assertThat(summary.has("scheduled_24h")).isFalse();
        assertThat(summary.has("disabled_categories")).isFalse();
        assertThat(summary.path("categories").isArray()).isTrue();
        assertThat(summary.path("categories")).isEmpty();
        // состояние доставки — из памяти писателя
        assertThat(summary.path("failed_writes").asLong()).isEqualTo(writer.failedCount());
        assertThat(summary.path("lost_writes").asLong()).isEqualTo(writer.lostCount());
        assertThat(summary.path("pending_writes").asLong()).isEqualTo(writer.pendingCount());

        for (String path : new String[]{"/api/user-activity", "/api/user-activity/export", "/api/user-activity/integrity"}) {
            JsonNode body = objectMapper.readTree(mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                    .andExpect(status().isServiceUnavailable()).andReturn().getResponse().getContentAsString());
            assertThat(body.path("error").path("code").asText()).as(path).isEqualTo("audit_journal_unavailable");
            assertThat(body.path("error").path("message").asText()).isEqualTo(
                    "The activity journal is unavailable and cannot be read. Try again later.");
        }
        // отказ хранилища — не внутренняя ошибка: без стектрейса на каждое чтение
        assertThat(output).doesNotContain("request_failed error_code=internal_error");
    }

    @Test
    void readableJournalAnswersAsBefore() throws Exception {
        String token = adminToken();

        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
        assertThat(summary.path("counts_available").asBoolean()).isTrue();
        assertThat(summary.path("total_24h").isNumber()).isTrue();
        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/integrity").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }
}

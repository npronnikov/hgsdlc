package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.application.useractivity.service.AuditMetrics;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * База журнала недоступна с самого старта: экземпляр всё равно поднимается — хранилище открывается в фоне
 * с повторами. Операции вне журнала выполняются как обычно, их события ждут хранилища в очереди писателя,
 * а чтение журнала отвечает 503 с кодом журнала, пока хранилище не открылось.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "user-audit.store.url=jdbc:h2:tcp://127.0.0.1:1/journal-unreachable",
        "user-audit.store.connection-timeout-millis=250"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StartupWithoutJournalStoreIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";

    @Autowired
    private org.springframework.context.ApplicationContext context;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AuditStore auditStore;
    @Autowired
    private UserActivityWriter writer;

    @Test
    void platformAnswersWhileTheJournalStoreIsUnreachableFromTheStart() throws Exception {
        // старт не ждал базу журнала: первая попытка фоновой нити открытия закончилась отказом
        assertThat(auditStore.awaitOpened(Duration.ofSeconds(5))).isFalse();
        assertThat(auditStore.isReady()).isFalse();
        assertThat(auditStore.unavailableReason()).contains("activity journal store");

        // операции вне журнала отвечают как обычно
        MvcResult login = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY)).andExpect(status().isOk()).andReturn();
        String token = objectMapper.readTree(login.getResponse().getContentAsString()).path("data").path("token").asText();
        mockMvc.perform(get("/api/projects").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        // их события не написаны в нити запроса и не потеряны: писатель отвергнут хранилищем, события ждут
        awaitDeliveryFailing();
        assertThat(writer.pendingCount()).isPositive();
        assertThat(writer.lostCount()).isZero();
        assertThat(writer.droppedCount()).isZero();

        // чтение журнала — отказ 503 с кодом журнала, а не внутренняя ошибка
        String admin = adminToken();
        for (String path : new String[]{"/api/user-activity", "/api/user-activity/export"}) {
            JsonNode body = objectMapper.readTree(mockMvc.perform(get(path).header("Authorization", "Bearer " + admin))
                    .andExpect(status().isServiceUnavailable()).andReturn().getResponse().getContentAsString());
            assertThat(body.path("error").path("code").asText()).as(path).isEqualTo("audit_journal_unavailable");
        }
    }

    private String adminToken() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(LOGIN_BODY)).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    /** Писатель уже отвергнут хранилищем: события ждут повтора. */
    private void awaitDeliveryFailing() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!writer.deliveryFailing()) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not attempt the queued events");
            }
            Thread.sleep(20);
        }
    }

    /** Метрики журнала привязаны к реестру приложения: без импорта компонента все счётчики — пустые операции. */
    @Test
    void journalMetricsAreBoundToTheApplicationRegistry() {
        assertThat(context.getBean(AuditMetrics.class).registered()).isTrue();
        assertThat(context.getBean(MeterRegistry.class).find("audit_queue_size").gauge()).isNotNull();
    }
}

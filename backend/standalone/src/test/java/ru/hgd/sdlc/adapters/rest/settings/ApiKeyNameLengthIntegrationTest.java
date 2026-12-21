package ru.hgd.sdlc.adapters.rest.settings;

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
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Имя ключа длиннее колонки хранения — неверный ввод, а не сбой сервера. */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiKeyNameLengthIntegrationTest {

    private static final String AUTHORIZATION = "Authorization";
    private static final String MAX_LENGTH_MESSAGE = "API key name must be at most 255 characters";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;

    @Test
    void nameLongerThanTheStorageColumnIsRejectedLikeOtherInvalidInput() throws Exception {
        String token = adminToken();
        long keysBefore = keys();

        createKey(token, "k".repeat(300))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value(MAX_LENGTH_MESSAGE));
        createKey(token, "у".repeat(256))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(MAX_LENGTH_MESSAGE));
        assertThat(keys()).isEqualTo(keysBefore);

        // граница включающая
        String created = createKey(token, "k".repeat(255)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        mockMvc.perform(post("/api/settings/api-keys/" + keyId(created) + "/revoke")
                        .header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        // отклонённая попытка записана, как любая другая
        UserActivityEventEntity rejected = awaitEvent("api_key.create_failed");
        assertThat(rejected.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(rejected.getErrorMessage()).isEqualTo(MAX_LENGTH_MESSAGE);
    }

    private ResultActions createKey(String token, String name) throws Exception {
        return mockMvc.perform(post("/api/settings/api-keys")
                .header(AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "name", name,
                        "expires_at", Instant.now().plusSeconds(3600).toString(),
                        "allowed_project_ids", Set.of(UUID.randomUUID().toString())))));
    }

    private String keyId(String response) throws Exception {
        return objectMapper.readTree(response).path("data").path("key").path("id").asText();
    }

    private long keys() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM api_keys", Long.class);
    }

    private String adminToken() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private UserActivityEventEntity awaitEvent(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : activityRepository.findEvents(new UserActivityEventFilter(
                    null, List.of(UserActivityType.SECRET_VIEW.name()), null, null, null, null, null, null, null,
                    null, null), 200)) {
                if (action.equals(event.getAction()) && MAX_LENGTH_MESSAGE.equals(event.getErrorMessage())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no journal event " + action);
        return null;
    }
}

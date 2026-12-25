package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Команда над запуском, которой нечего менять, — отмена уже завершённого или останавливающегося запуска,
 * возобновление завершённого, повтор публикации уже опубликованного: клиент получает прежний успешный
 * ответ, и журнал записывает его как успех — с кодом ответа, без причины и без снимка строки запуска.
 * Был ли эффект, журналу не известно: состояние запуска вокруг контроллера он не читает, пометки
 * «без эффекта» и кодов {@code run_already_*} у события нет. Неудачная команда записывается с той
 * ошибкой, которую получил клиент.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunCommandWithoutEffectJournalIntegrationTest extends RuntimeIntegrationTestBase {

    private static final java.time.Duration AWAIT = java.time.Duration.ofSeconds(8);

    @Autowired
    private UserActivityRepository activityRepository;

    private Project project;
    private String owner;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        configureRuntime(tempDir, null);
        project = createProject("file:///unused");
        owner = "test";
        token = loginAsTestUser();
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void cancelOfAFinishedRunIsJournaledByTheResponseTheClientGot(RunStatus status) throws Exception {
        UUID runId = run(status);

        mockMvc.perform(command("/api/runs/{runId}/cancel", runId).content("{\"comment\":\"too late\"}"))
                .andExpect(status().isOk());

        UserActivityEventEntity event = await("runs.cancel", runId);
        // ответ клиенту успешен — таким же его знает и журнал: ни причины, ни пометки об отсутствии эффекта
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isNull();
        assertThat(event.getErrorMessage()).isNull();
        JsonNode details = details(event);
        assertThat(details.has("effect")).isFalse();
        assertThat(details.has("changes")).isFalse();
        assertThat(details.has("before")).isFalse();
        assertThat(details.has("after")).isFalse();
        // комментарий запроса — свободный текст: остаётся только факт обращения
        assertThat(details.has("comment")).isFalse();
        assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("too late");
        assertThat(event.getUserId()).isEqualTo(owner);
        assertThat(event.getEntityType()).isEqualTo("run");
        // в пути — только запуск: проект журналу запрос не называет
        assertThat(event.getEntityId()).isEqualTo(runId.toString());
        assertThat(event.getProjectId()).isNull();
        // запуск не тронут
        assertThat(runRepository.findStatusById(runId)).contains(status);
    }

    /** Повторная отмена запуска, который уже останавливается: тот же ответ, что у первой, и строка успеха. */
    @Test
    void cancelOfAStoppingRunIsJournaledByTheResponseTheClientGot() throws Exception {
        UUID runId = run(RunStatus.STOPPING);

        mockMvc.perform(command("/api/runs/{runId}/cancel", runId)).andExpect(status().isAccepted());

        UserActivityEventEntity event = await("runs.cancel", runId);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(202);
        assertThat(event.getErrorCode()).isNull();
        assertThat(details(event).has("effect")).isFalse();
        assertThat(runRepository.findStatusById(runId)).contains(RunStatus.STOPPING);
    }

    /** Отмена запуска, который ещё идёт, — рядовое успешное действие. */
    @Test
    void cancelOfARunInProgressIsJournaledAsASuccess() throws Exception {
        UUID runId = run(RunStatus.QUEUED);

        mockMvc.perform(command("/api/runs/{runId}/cancel", runId)).andExpect(status().isAccepted());

        UserActivityEventEntity event = await("runs.cancel", runId);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(202);
        assertThat(event.getErrorCode()).isNull();
        // команду исполнили: запуск больше не стоит в очереди
        assertThat(runRepository.findStatusById(runId)).isNotEqualTo(java.util.Optional.of(RunStatus.QUEUED));
    }

    /** Возобновление завершённого запуска ничего не изменяет: запуск остаётся в своём статусе, строка — успех. */
    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void resumeOfAFinishedRunIsJournaledByTheResponseTheClientGot(RunStatus status) throws Exception {
        UUID runId = run(status);

        mockMvc.perform(command("/api/runs/{runId}/resume", runId)).andExpect(status().isOk());

        UserActivityEventEntity event = await("runs.resume", runId);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isNull();
        assertThat(details(event).has("effect")).isFalse();
        assertThat(runRepository.findStatusById(runId)).contains(status);
    }

    /** Повтор публикации уже опубликованного запуска ничего не публикует и записывается успехом. */
    @Test
    void publishRetryOfACompletedRunIsJournaledByTheResponseTheClientGot() throws Exception {
        UUID runId = run(RunStatus.COMPLETED);

        mockMvc.perform(command("/api/runs/{runId}/publish/retry", runId)).andExpect(status().isOk());

        UserActivityEventEntity event = await("runs.publish.retry.create", runId);
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(event.getStatusCode()).isEqualTo(200);
        assertThat(event.getErrorCode()).isNull();
        assertThat(details(event).has("effect")).isFalse();
    }

    /** Неудачная команда записывается с той ошибкой, которую получил клиент. */
    @Test
    void failedCommandOverARunIsJournaledWithItsOwnError() throws Exception {
        UUID unknown = UUID.randomUUID();

        mockMvc.perform(command("/api/runs/{runId}/cancel", unknown)).andExpect(status().isNotFound());

        UserActivityEventEntity event = await("runs.cancel", unknown);
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getStatusCode()).isEqualTo(404);
        assertThat(event.getErrorCode()).isEqualTo("not_found");
        assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("effect");
    }

    // ---------- helpers ----------

    private MockHttpServletRequestBuilder command(String route, UUID runId) {
        return post(route, runId).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    /** Запуск, принадлежащий локальному исполнителю, в заданном статусе. */
    private UUID run(RunStatus status) {
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("no-effect@1.0").flowSnapshotJson("{}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).launchParamsJson("{}")
                .status(status).currentNodeId("work").featureRequest("no effect")
                .createdBy(owner).createdAt(Instant.now()).build()).getId();
    }

    private UserActivityEventEntity await(String action, UUID runId) throws InterruptedException {
        long deadline = System.nanoTime() + AWAIT.toNanos();
        List<UserActivityEventEntity> seen = List.of();
        while (System.nanoTime() < deadline) {
            seen = activityRepository.findEvents(new UserActivityEventFilter(
                    null, List.of(UserActivityType.USER_MUTATION.name()), null, null, null, null, null, null, null,
                    null, null), 500);
            for (UserActivityEventEntity event : seen) {
                if (action.equals(event.getAction()) && runId.toString().equals(event.getEntityId())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no " + action + " event for run " + runId + "; found "
                + seen.stream().map(event -> event.getAction()).toList());
    }

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return event.getDetailsJson() == null ? objectMapper.readTree("{}") : objectMapper.readTree(event.getDetailsJson());
    }
}

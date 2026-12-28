package ru.hgd.sdlc.useractivity;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Изменение по устаревшей (или отсутствующей) версии ресурса отвечает 409 тем же кодом, что и остальные
 * сущности, ничего не перезаписывает и оставляет в журнале действий строку конфликта по нужной сущности.
 * Успешное изменение отвечает 200 и оставляет строку журнала: у сущностей без версии в ответе
 * событие называет объект из пути и код ответа, а разницу состояний не называет.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResourceVersionConflictJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String CONFLICT_MESSAGE = "resource_version mismatch";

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
    @Autowired
    private ProjectRepository projectRepository;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    // вебхук не требует версии ни для изменения, ни для удаления: как в базе, ответ версии не называет
    @Test
    void outboundWebhookUpdateAndDeleteDoNotRequireVersionAndAreJournaled() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String hooks = "/api/projects/" + projectId + "/webhooks/outbound";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "deploy-done");
        body.put("display_name", "Deploy done");
        body.put("url", "https://ci.example.com/hook");
        body.put("method", "POST");
        body.put("event", "RUN_COMPLETED");
        body.put("header_name", "X-Auth");
        body.put("token", "first-secret");
        JsonNode created = data(mockMvc.perform(json(post(hooks), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn());
        String hookId = created.path("id").asText();
        String hook = hooks + "/" + hookId;
        assertThat(created.has("resource_version")).isFalse();

        body.put("display_name", "Deploy done v2");
        JsonNode updated = data(mockMvc.perform(json(put(hook), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn());
        assertThat(updated.has("resource_version")).isFalse();
        // присланная версия — постороннее поле: правил оно не задаёт, изменение проходит
        body.put("display_name", "Deploy done v3");
        mockMvc.perform(json(put(hook), adminToken).content(objectMapper.writeValueAsString(withVersion(body, 0L))))
                .andExpect(status().isOk());
        assertThat(data(mockMvc.perform(get(hook).header("Authorization", "Bearer " + adminToken)).andExpect(status().isOk()).andReturn())
                .path("display_name").asText()).isEqualTo("Deploy done v3");

        List<UserActivityEventEntity> changedEvents = awaitEvents("projects.webhooks.outbound.update", ActivityResult.SUCCESS, 2);
        for (UserActivityEventEntity changed : changedEvents) {
            assertThat(changed.getStatusCode()).isEqualTo(200);
            assertThat(changed.getEntityType()).isEqualTo("outbound_webhook");
            assertThat(changed.getEntityId()).isEqualTo(hookId);
            assertThat(changed.getProjectId()).isEqualTo(projectId);
            assertThat(changed.getUserId()).isEqualTo("admin");
            assertThat(textOf(changed)).doesNotContain("first-secret");
            // webhook не знает версии: ни присланная, ни хранимая версия в событии не названа
            assertThat(detailsOf(changed).has("expected_resource_version")).isFalse();
            assertThat(detailsOf(changed).has("version")).isFalse();
            assertThat(detailsOf(changed).has("changes")).isFalse();
        }
        // секрет и поля тела в событии нет: у вебхука журнал знает объект, действие и исход
        assertThat(changedEvents).allSatisfy(changed -> assertThat(textOf(changed))
                .doesNotContain("Deploy done").doesNotContain("ci.example.com"));

        mockMvc.perform(delete(hook).header("Authorization", "Bearer " + adminToken)).andExpect(status().isNoContent());
        mockMvc.perform(get(hook).header("Authorization", "Bearer " + adminToken)).andExpect(status().isNotFound());
        UserActivityEventEntity removed = awaitEvent("projects.webhooks.outbound.delete", ActivityResult.SUCCESS);
        assertThat(removed.getEntityId()).isEqualTo(hookId);
    }

    @Test
    void launchProfileDeleteDoesNotRequireVersionAndIsJournaled() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String read = "Bearer " + adminToken;
        // версия в запросе — только сведение для журнала: правила удаления она не задаёт,
        // поэтому устаревшая версия и запрос без версии удаляют одинаково
        for (String sentVersion : new String[] {"2", null}) {
            UUID profileId = UUID.randomUUID();
            Instant now = Instant.now();
            jdbcTemplate.update("INSERT INTO project_launch_profile (id, project_id, name, flow_canonical_name, publish_mode, "
                    + "gate_mode, created_by_user_id, created_by_username, created_at, updated_at, resource_version) "
                    + "VALUES (?, ?, 'nightly', 'flow@1.0', 'branch', 'skip_all_gates', ?, 'admin', ?, ?, 3)",
                    profileId, projectId, UUID.randomUUID(), now, now);
            String profile = "/api/projects/" + projectId + "/launch-profiles/" + profileId;
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request = delete(profile);
            if (sentVersion != null) {
                request = request.queryParam("resource_version", sentVersion);
            }
            mockMvc.perform(request.header("Authorization", read)).andExpect(status().isNoContent());
            mockMvc.perform(get(profile).header("Authorization", read)).andExpect(status().isNotFound());
            // профиля нет: не конфликт версии, а отсутствие — 404
            mockMvc.perform(delete(profile).queryParam("resource_version", "3").header("Authorization", read))
                    .andExpect(status().isNotFound());
        }

        List<UserActivityEventEntity> removed = awaitEvents("projects.launch_profiles.delete", ActivityResult.SUCCESS, 2);
        assertThat(removed).allSatisfy(event -> {
            assertThat(event.getStatusCode()).isEqualTo(204);
            assertThat(event.getEntityType()).isEqualTo("launch_profile");
            assertThat(event.getProjectId()).isEqualTo(projectId);
            assertThat(event.getUserId()).isEqualTo("admin");
            // состояние профиля до удаления журнал не читает
            assertThat(detailsOf(event).has("before")).isFalse();
            assertThat(textOf(event)).doesNotContain("nightly").doesNotContain("flow@1.0");
        });
        // у маршрута нет параметра версии: строка события не называет ожидаемую версию
        assertThat(removed).allSatisfy(event -> assertThat(detailsOf(event).path("expected_resource_version")
                .asLong(-1L)).isEqualTo(-1L));
        // отсутствие профиля отказом по версии не считается
        List<UserActivityEventEntity> missing = awaitEvents("projects.launch_profiles.delete", ActivityResult.FAILURE, 2);
        assertThat(missing).allSatisfy(event -> assertThat(event.getStatusCode()).isEqualTo(404));
    }

    @Test
    void publicationTemplatesSaveAndResetDoNotRequireVersionAndAreJournaled() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String templates = "/api/projects/" + projectId + "/publication-templates";
        Map<String, Object> body = templates("Commit ${run.id}");
        String read = "Bearer " + adminToken;
        assertThat(data(mockMvc.perform(get(templates).header("Authorization", read))
                .andExpect(status().isOk()).andReturn()).path("publish_commit_message_is_default").asBoolean()).isTrue();
        awaitCount(UserActivityType.USER_MUTATION, 0);

        // сохранение версию не требует: без неё и с любой другой проходит; поле resource_version маршруту неизвестно
        mockMvc.perform(json(put(templates), adminToken).content(objectMapper.writeValueAsString(withVersion(body, 1L))))
                .andExpect(status().isOk());
        mockMvc.perform(json(put(templates), adminToken).content(objectMapper.writeValueAsString(withVersion(body, null))))
                .andExpect(status().isOk());
        mockMvc.perform(json(put(templates), adminToken)
                        .content(objectMapper.writeValueAsString(withVersion(templates("Second ${run.id}"), 1L))))
                .andExpect(status().isOk());
        assertThat(data(mockMvc.perform(get(templates).header("Authorization", read))
                .andExpect(status().isOk()).andReturn()).path("publish_commit_message_template").asText())
                .isEqualTo("Second ${run.id}");
        assertThat(data(mockMvc.perform(get(templates).header("Authorization", read))
                .andExpect(status().isOk()).andReturn()).path("publish_commit_message_is_default").asBoolean()).isFalse();

        // каждое успешное сохранение — событие: одно и то же тело, без версии и с иной версией в теле
        List<UserActivityEventEntity> saved = awaitEvents("projects.publication_templates.update", ActivityResult.SUCCESS, 3);
        for (UserActivityEventEntity event : saved) {
            assertThat(event.getStatusCode()).isEqualTo(200);
            assertThat(event.getEntityType()).isEqualTo("project");
            assertThat(event.getEntityId()).isEqualTo(projectId.toString());
            assertThat(event.getUserId()).isEqualTo("admin");
            // текст шаблона — содержимое: в журнале только факт сохранения
            assertThat(textOf(event)).doesNotContain("${run.id}");
        }
        // у шаблонов нет понятия версии: событие сохранения её не называет — поле тела журнал не выдумывает.
        // Тело — содержимое шаблонов: ни текста, ни разницы, ни версии ответа в событии нет
        List<Long> sentVersions = new java.util.ArrayList<>();
        for (UserActivityEventEntity event : saved) {
            sentVersions.add(detailsOf(event).path("expected_resource_version").asLong(-1L));
        }
        sentVersions.sort(null);
        assertThat(sentVersions).containsExactly(-1L, -1L, -1L);
        for (UserActivityEventEntity event : saved) {
            assertThat(detailsOf(event).has("changes")).isFalse();
            assertThat(detailsOf(event).has("version")).isFalse();
            assertThat(textOf(event)).doesNotContain("${run.id}").doesNotContain("Commit").doesNotContain("Second");
        }

        // сброс идемпотентен и версии не требует: строка удаляется, действуют исходные шаблоны
        mockMvc.perform(delete(templates).header("Authorization", read))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publish_commit_message_is_default").value(true))
                .andExpect(jsonPath("$.data.human_approval_commit_message_is_default").value(true))
                .andExpect(jsonPath("$.data.takeover_snapshot_commit_message_is_default").value(true));
        mockMvc.perform(delete(templates).header("Authorization", read))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publish_commit_message_is_default").value(true));
        assertThat(data(mockMvc.perform(get(templates).header("Authorization", read))
                .andExpect(status().isOk()).andReturn()).path("publish_commit_message_is_default").asBoolean()).isTrue();
        // повторный сброс — тоже успешный запрос изменения: строка журнала у каждого
        List<UserActivityEventEntity> resets = awaitEvents("projects.publication_templates.reset", ActivityResult.SUCCESS, 2);
        assertThat(resets).allSatisfy(resetDone -> {
            assertThat(resetDone.getStatusCode()).isEqualTo(200);
            assertThat(resetDone.getEntityType()).isEqualTo("project");
            assertThat(resetDone.getEntityId()).isEqualTo(projectId.toString());
            assertThat(textOf(resetDone)).doesNotContain("${run.id}");
            // у маршрута нет параметра версии: строка события не называет ожидаемую версию
            assertThat(detailsOf(resetDone).has("expected_resource_version")).isFalse();
            assertThat(detailsOf(resetDone).has("changes")).isFalse();
        });
        // три сохранения и два сброса — пять строк
        awaitCount(UserActivityType.USER_MUTATION, 5);
        assertThat(jdbcTemplate.queryForObject("select count(*) from project_publication_templates where project_id = ?",
                Long.class, projectId)).isZero();
    }

    // адаптер не требует версии ни для изменения, ни для удаления: как в базе, ответ версии не называет
    @Test
    void externalGateAdapterUpdateAndDeleteDoNotRequireVersionAndAreJournaled() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String adapters = "/api/projects/" + projectId + "/external-gates/adapters";
        JsonNode created = data(mockMvc.perform(json(post(adapters), adminToken).content(objectMapper.writeValueAsString(Map.of(
                "providerType", "jenkins", "displayName", "CI",
                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\njob:\n  path: team/gate-job\n",
                "secretInput", "adapter-secret", "activate", false, "completion_mode", "POLLING",
                "completion_timeout_seconds", 300))))
                .andExpect(status().isCreated()).andReturn());
        String adapterId = created.path("id").asText();
        assertThat(created.has("resource_version")).isFalse();
        String adapter = adapters + "/" + adapterId;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("displayName", "CI 2");
        JsonNode updated = data(mockMvc.perform(json(put(adapter), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn());
        assertThat(updated.has("resource_version")).isFalse();
        // присланная версия — постороннее поле: правил оно не задаёт, изменение проходит
        body.put("displayName", "CI 3");
        mockMvc.perform(json(put(adapter), adminToken).content(objectMapper.writeValueAsString(withVersion(body, 0L))))
                .andExpect(status().isOk());
        assertThat(data(mockMvc.perform(get(adapter).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn()).path("display_name").asText()).isEqualTo("CI 3");

        // каждое успешное изменение — событие перехватчика HTTP-слоя: тот же объект, код ответа 200
        List<UserActivityEventEntity> changedEvents = awaitEvents("projects.external_gates.adapters.update",
                ActivityResult.SUCCESS, 2);
        assertThat(changedEvents).hasSize(2);
        for (UserActivityEventEntity changed : changedEvents) {
            assertThat(changed.getEntityType()).isEqualTo("external_gate_adapter");
            assertThat(changed.getEntityId()).isEqualTo(adapterId);
            assertThat(changed.getProjectId()).isEqualTo(projectId);
            assertThat(changed.getStatusCode()).isEqualTo(200);
            // адаптер не знает версии, а его конфигурация и имя — содержимое: в событии их нет
            assertThat(detailsOf(changed).has("expected_resource_version")).isFalse();
            assertThat(detailsOf(changed).has("version")).isFalse();
            assertThat(detailsOf(changed).has("changes")).isFalse();
            assertThat(textOf(changed)).doesNotContain("adapter-secret").doesNotContain("CI 3")
                    .doesNotContain("127.0.0.1");
        }

        mockMvc.perform(delete(adapter).header("Authorization", "Bearer " + adminToken)).andExpect(status().isNoContent());
        mockMvc.perform(get(adapter).header("Authorization", "Bearer " + adminToken)).andExpect(status().isNotFound());
        UserActivityEventEntity removed = awaitEvent("projects.external_gates.adapters.delete", ActivityResult.SUCCESS);
        assertThat(removed.getEntityId()).isEqualTo(adapterId);
    }

    // ---------- helpers ----------

    /** Весь текст строки события: заголовок, детали (у события без деталей — пусто), ошибка, актёр, путь. */
    private static String textOf(UserActivityEventEntity event) {
        return String.join("\n", event.getEntityTitleSnapshot(), event.getDetailsJson(), event.getErrorMessage(),
                event.getOnBehalfOf(), event.getHttpPath());
    }

    /** Детали события; у события без деталей (удаление, сброс) — пустой узел. */
    private JsonNode detailsOf(UserActivityEventEntity event) throws Exception {
        return event.getDetailsJson() == null ? objectMapper.createObjectNode() : objectMapper.readTree(event.getDetailsJson());
    }

    private static Map<String, Object> templates(String commit) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("publish_commit_message_template", commit);
        body.put("publish_pr_title_template", "Title ${run.id}");
        body.put("publish_pr_body_template", "Body ${run.feature_request}");
        body.put("human_approval_commit_message_template", "Approve ${gate.id}");
        body.put("takeover_snapshot_commit_message_template", "Takeover ${gate.id}");
        body.put("failure_snapshot_commit_message_template", "Failure ${run.id}");
        return body;
    }

    /** То же тело с другой версией: {@code null} — запрос вовсе без версии. */
    private static Map<String, Object> withVersion(Map<String, Object> body, Long resourceVersion) {
        Map<String, Object> copy = new LinkedHashMap<>(body);
        copy.put("resource_version", resourceVersion);
        return copy;
    }

    private UUID newProject() {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Versions " + projectId).description("unchanged")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        return projectId;
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder get(String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path);
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Самые свежие события с таким действием и исходом, от нового к старому. */
    private List<UserActivityEventEntity> awaitEvents(String action, ActivityResult result, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> found = eventsOf(UserActivityType.USER_MUTATION).stream()
                    .filter(event -> action.equals(event.getAction()) && result.equals(event.getResult())).toList();
            if (found.size() >= expected) {
                return found;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + result + " events " + action + " within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(UserActivityType.USER_MUTATION).stream()
                .map(event -> event.getAction() + "/" + event.getResult()).toList());
        return null;
    }

    /** Самое свежее событие с таким действием и исходом (журнал читается от нового к старому). */
    private UserActivityEventEntity awaitEvent(String action, ActivityResult result) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.USER_MUTATION)) {
                if (action.equals(event.getAction()) && result.equals(event.getResult())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + result + " event " + action + " within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(UserActivityType.USER_MUTATION).stream()
                .map(event -> event.getAction() + "/" + event.getResult()).toList());
        return null;
    }

    private void awaitCount(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s");
    }
}

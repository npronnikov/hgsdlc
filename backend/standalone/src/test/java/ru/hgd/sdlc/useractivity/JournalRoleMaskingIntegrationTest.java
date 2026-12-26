package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Кто что видит в журнале: аудитору открыты контекст и данные каждого события, администратору без роли
 * аудитора — только факт записи: время, класс действия, результат и HTTP-статус. Маскировка делает
 * сервер, и на уровне хранилища: такому читателю из базы выбираются только столбцы факта, а выборка
 * по пользователю, проекту, сущности и свободным поиском ему закрыта.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalRoleMaskingIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String LOGIN_BODY = "{\"username\":\"%s\",\"password\":\"%s\"}";
    /**
     * Поля факта записи — ровно их администратор без роли аудитора получает в строке списка: время,
     * класс действия, результат и HTTP-статус. Тот же список — столбцы, которые хранилище выбирает
     * из базы такому читателю, и тот же состав у его строки в файле выгрузки.
     */
    private static final List<String> FACT_FIELDS = UserActivityFacts.FIELDS;
    /** Служебные столбцы строки: читатель факта не получает и их — ни с значением, ни с null. */
    private static final List<String> SERVICE_FIELDS = List.of(
            "seq", "schema_version", "error_code", "is_scheduled", "coalesce_count");
    /** Всё, что отвечает на вопросы «кто», «над чем», «откуда» и «что именно изменилось». */
    private static final List<String> CONTEXT_AND_DATA_FIELDS = List.of(
            "user_id", "username_snapshot", "entity_type", "entity_id", "entity_title", "project_id", "ip", "user_agent", "http_method", "http_path", "on_behalf_of", "request_id", "session_id", "auth_method", "source_node", "error_message", "details");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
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


    @Test
    void administratorSeesTheFactOfAnEventAndTheAuditorSeesTheWholeOfIt() throws Exception {
        String admin = adminToken();
        String createdUsername = "mask." + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String createdId = createUser(admin, createdUsername).path("id").asText();
        awaitIdle();

        JsonNode asAdmin = newest(admin, "ADMIN_USER_CHANGED");
        assertThat(asAdmin.path("action").asText()).isEqualTo("admin.users.create");

        // факт записи — время, класс действия, результат и HTTP-статус: каждое поле на месте и заполнено
        for (String field : FACT_FIELDS) {
            assertThat(asAdmin.has(field)).as(field).isTrue();
            assertThat(asAdmin.path(field).asText()).as(field).isNotBlank();
        }
        assertThat(asAdmin.path("status_code").asInt()).isEqualTo(201);
        assertThat(asAdmin.has("masked")).isFalse();
        // других ключей в строке нет: она состоит ровно из полей факта
        List<String> adminFields = fieldsOf(asAdmin);
        assertThat(adminFields).containsExactlyElementsOf(UserActivityFacts.FIELDS);
        // контекст и данные в ответе отсутствуют целиком: не пустые, не затёртые — их просто нет
        assertThat(adminFields).doesNotContainAnyElementsOf(CONTEXT_AND_DATA_FIELDS);
        // служебные столбцы строки — номер, версия схемы, код ошибки, признак расписания, счётчик слияния — тоже
        assertThat(adminFields).doesNotContainAnyElementsOf(SERVICE_FIELDS);
        assertThat(data(list(admin, Map.of("types", "ADMIN_USER_CHANGED"))).path("masked").asBoolean()).isTrue();

        // аудитор видит то же событие целиком — с тем контекстом и служебными столбцами, которых нет у администратора
        JsonNode asAuditor = eventOfCreatedUser(auditorToken(), createdId);
        assertThat(asAuditor.has("masked")).isFalse();
        assertThat(asAuditor.path("user_id").asText()).isEqualTo("admin");
        assertThat(asAuditor.path("entity_type").asText()).isEqualTo("user");
        assertThat(asAuditor.path("entity_id").asText()).isEqualTo(createdId);
        assertThat(asAuditor.path("ip").asText()).isNotBlank();
        assertThat(asAuditor.path("http_method").asText()).isEqualTo("POST");
        assertThat(asAuditor.path("http_path").asText()).isEqualTo("/api/admin/users");
        assertThat(asAuditor.path("request_id").asText()).isNotBlank();
        assertThat(asAuditor.path("session_id").asText()).isNotBlank();
        assertThat(asAuditor.path("auth_method").asText()).isEqualTo("session");
        // сведений у строки перехватчика может не быть: маскировщику нечего закрывать
        assertThat(asAuditor.path("seq").asLong()).isPositive();
        assertThat(asAuditor.path("schema_version").asInt()).isPositive();
        assertThat(asAuditor.path("is_scheduled").isBoolean()).isTrue();
        assertThat(asAuditor.path("coalesce_count").asInt()).isPositive();
        // поля факта у обоих одни и те же — с теми же значениями
        for (String field : FACT_FIELDS) {
            assertThat(asAdmin.path(field)).as(field).isEqualTo(asAuditor.path(field));
        }
        assertThat(asAuditor.path("status_code").asInt()).isEqualTo(201);
        // всё, что у аудитора есть сверх полей факта, — контекст, данные или служебный столбец: у администратора их нет
        List<String> auditorOnly = fieldsOf(asAuditor);
        auditorOnly.removeAll(UserActivityFacts.FIELDS);
        assertThat(auditorOnly).contains("seq", "schema_version", "is_scheduled", "coalesce_count", "user_id",
                "entity_id", "ip", "request_id");
        assertThat(adminFields).doesNotContainAnyElementsOf(auditorOnly);
        assertThat(data(list(auditorToken(), Map.of("types", "ADMIN_USER_CHANGED"))).has("masked")).isFalse();
    }

    // читателю факта хранилище отдаёт из базы только столбцы факта: собранный в приложении репозиторий журнала
    // умеет выбирать столбцы — иначе чтение молча возвращалось бы к целой строке и обрезке в памяти
    @Test
    void journalStoreSelectsTheFactColumnsForTheReaderWithoutContext() {
        assertThat(activityRepository).isInstanceOf(UserActivityFacts.ColumnReader.class);
        assertThat(UserActivityFacts.FIELDS).containsExactly("occurred_at", "event_type", "category", "action", "result",
                "status_code");
    }

    // иначе маскировка строк обходилась бы выборкой: «все события этого пользователя»
    @Test
    void administratorCannotSelectByUserProjectEntityOrSearch() throws Exception {
        String auditor = auditorToken();
        Map<String, String> contextFilters = new LinkedHashMap<>();
        contextFilters.put("user", "admin");
        contextFilters.put("q", "admin");
        contextFilters.put("project_id", "11111111-1111-1111-1111-111111111111");
        contextFilters.put("entity_type", "user");
        contextFilters.put("entity_id", "42");
        for (Map.Entry<String, String> filter : contextFilters.entrySet()) {
            assertThat(objectMapper.readTree(list(adminToken(), Map.of(filter.getKey(), filter.getValue()))
                    .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString())
                    .path("error").path("code").asText()).as(filter.getKey()).isEqualTo("forbidden");
            mockMvc.perform(get("/api/user-activity/export").param(filter.getKey(), filter.getValue())
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isForbidden());
            list(auditor, Map.of(filter.getKey(), filter.getValue())).andExpect(status().isOk());
        }
        // тип, результат и время говорят о самом событии, а не о том, кто и над чем действовал
        list(adminToken(), Map.of("types", "ADMIN_USER_CHANGED", "result", "SUCCESS", "from", "2020-01-01T00:00:00Z"))
                .andExpect(status().isOk());
    }

    @Test
    void exportOfAnAdministratorIsMaskedAndOfAnAuditorIsNot() throws Exception {
        String admin = adminToken();
        String createdUsername = "exp." + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String createdId = createUser(admin, createdUsername).path("id").asText();
        awaitIdle();

        // сначала полная выгрузка, затем выгрузка администратора: событие о ней — последнее событие выгрузки
        MvcResult whole = export(auditorToken(), "types", "ADMIN_USER_CHANGED");
        assertThat(whole.getResponse().getHeader("X-Export-Masked")).isNull();
        MvcResult masked = export(admin, "types", "ADMIN_USER_CHANGED");
        assertThat(masked.getResponse().getHeader("X-Export-Masked")).isEqualTo("true");

        List<String> header = cells(masked, 0);
        assertThat(header).isEqualTo(cells(whole, 0));
        List<String> maskedRow = rowOfAction(masked, header, "admin.users.create");
        List<String> wholeRow = rowOfAction(whole, header, "admin.users.create");
        List<String> maskedColumns = new java.util.ArrayList<>(CONTEXT_AND_DATA_FIELDS);
        maskedColumns.remove("details");
        // HTTP-статус — поле факта записи, а не контекст
        maskedColumns.remove("status_code");
        maskedColumns.add("details_json");
        for (String column : maskedColumns) {
            assertThat(maskedRow.get(header.indexOf(column))).as(column).isEqualTo("[masked]");
        }
        // в полной выгрузке контекст на месте: пустая ячейка читалась бы как «значения не было»
        // сведений у строки перехватчика может не быть: пустая ячейка допустима только там
        for (String column : List.of("user_id", "username_snapshot", "entity_type", "entity_id", "ip", "http_path",
                "request_id", "session_id", "auth_method")) {
            assertThat(wholeRow.get(header.indexOf(column))).as(column).isNotBlank().isNotEqualTo("[masked]");
        }
        // столбцы факта в файле читателя без контекста — те же, что в полной выгрузке
        for (String column : UserActivityFacts.FIELDS) {
            assertThat(maskedRow.get(header.indexOf(column))).as(column).isEqualTo(wholeRow.get(header.indexOf(column)));
        }
        assertThat(maskedRow.get(header.indexOf("schema_version"))).isEqualTo("[masked]");
        // имя учётной записи — свободный текст: журнал не хранит его ни для одной из ролей, строка названа идентификатором
        assertThat(masked.getResponse().getContentAsString()).doesNotContain(createdUsername);
        String wholeExport = whole.getResponse().getContentAsString();
        assertThat(wholeExport).doesNotContain(createdUsername);
        assertThat(wholeExport).contains(createdId);

        // выгрузка без контекста отмечена и в событии о ней; событие о полной выгрузке отметки не имеет
        awaitIdle();
        JsonNode exports = data(list(auditorToken(), Map.of("types", "EXPORT"))).path("items");
        assertThat(exports.get(0).path("details").path("masked").asBoolean()).isTrue();
        assertThat(exports.get(1).path("details").path("masked").asBoolean()).isFalse();
    }

    @Test
    void summaryIsOpenToAdministratorAndAuditorAlike() throws Exception {
        for (String token : List.of(adminToken(), auditorToken())) {
            mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                            .jsonPath("$.data.counts_available").value(true))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                            .jsonPath("$.data.total_24h").isNumber());
        }
    }

    /** Событие с полным контекстом: администратор создал учётную запись. */
    private JsonNode createUser(String adminToken, String username) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Masked " + username.substring(5));
        body.put("password", "password123");
        body.put("global_role", "FLOW_CONFIGURATOR");
        MvcResult result = mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .header("User-Agent", "JournalMasking/1")
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    /** Писатель один и соблюдает очередь: зонд появляется в таблице только после всего, что пришло раньше него. */
    private void awaitIdle() throws InterruptedException {
        UUID probe = JournalProbe.enqueue(writer);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!JournalProbe.written(activityRepository, probe) || writer.pendingCount() != 0) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not drain the journal within " + AWAIT_TIMEOUT_SECONDS + "s");
            }
            Thread.sleep(20);
        }
    }

    private JsonNode newest(String token, String type) throws Exception {
        JsonNode items = data(list(token, Map.of("types", type))).path("items");
        assertThat(items.isEmpty()).as("events of type %s", type).isFalse();
        return items.get(0);
    }

    /** Событие создания учётной записи так, каким его видит читатель: ищется по объекту события — номера строки у факта записи нет. */
    private JsonNode eventOfCreatedUser(String token, String createdId) throws Exception {
        for (JsonNode item : data(list(token, Map.of("types", "ADMIN_USER_CHANGED"))).path("items")) {
            if ("admin.users.create".equals(item.path("action").asText())
                    && createdId.equals(item.path("entity_id").asText())) {
                return item;
            }
        }
        throw new AssertionError("event not found for the created user " + createdId);
    }

    /** Ключи строки ответа — в порядке выдачи. */
    private static List<String> fieldsOf(JsonNode event) {
        List<String> fields = new java.util.ArrayList<>();
        event.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private ResultActions list(String token, Map<String, String> params) throws Exception {
        var request = get("/api/user-activity").header("Authorization", "Bearer " + token);
        params.forEach(request::param);
        return mockMvc.perform(request);
    }

    /** Потоковая выгрузка: тело собирается, пока пишется поток ответа — ждём его окончания. */
    private MvcResult export(String token, String... params) throws Exception {
        var request = get("/api/user-activity/export").header("Authorization", "Bearer " + token);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        MvcResult opened = streaming.open(mockMvc, request, status().isOk());
        streaming.write(mockMvc, opened);
        return opened;
    }

    private JsonNode data(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private static List<String> cells(MvcResult export, int line) {
        return List.of(new String(export.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)
                .substring(1).split("\r\n")[line].split(";", -1));
    }

    private static List<String> rowOfAction(MvcResult export, List<String> header, String action) {
        String[] lines = new String(export.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8).substring(1).split("\r\n");
        int actionColumn = header.indexOf("action");
        for (String line : lines) {
            List<String> cells = List.of(line.split(";", -1));
            if (action.equals(cells.get(actionColumn))) {
                return cells;
            }
        }
        throw new AssertionError("row not found: " + action);
    }

    private String adminToken() {
        return login("admin", "admin");
    }

    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> login(JournalAuditor.USERNAME, JournalAuditor.PASSWORD));
    }

    private String login(String username, String password) {
        try {
            MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY.formatted(username, password)))
                    .andExpect(status().isOk()).andReturn();
            return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}

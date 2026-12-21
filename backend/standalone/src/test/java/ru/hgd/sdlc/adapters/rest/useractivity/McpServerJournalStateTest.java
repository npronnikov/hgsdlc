package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Состояние сервера MCP на настоящем конвейере: проекция из хранилища → разница «было — стало» →
 * маскировка деталей. Уровень PLAIN — порядок по умолчанию в интерфейсе, значение под ним
 * не имеет формы секрета, и узнать его можно только по имени заголовка или переменной.
 */
class McpServerJournalStateTest {

    private static final UUID SERVER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final String PATTERN = "/api/settings/mcp-servers/{id}";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(objectMapper);
    private final McpServerSettingsRepository mcpServers = mock(McpServerSettingsRepository.class);
    private final ActivityEntityChanges changes = new ActivityEntityChanges(new ActivityEntityProjection(
            null, null, mcpServers, null, null, null, null, null, null, null, null, null, null, objectMapper, Optional.empty()));

    @Test
    void plainValuesOfHeadersAndVariablesAreMaskedByTheirName() throws Exception {
        // форма конфигурации — из McpSettingsValidator: заголовки и переменные — списки «имя — значение»
        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(remote("CANARY-HDR-OLD", "CANARY-ENV-OLD", "on")),
                Optional.of(remote("CANARY-HDR-NEW", "CANARY-ENV-NEW", "off")));
        MockHttpServletRequest request = saved("PUT");

        changes.captureBefore(request, PATTERN);
        JsonNode update = objectMapper.readTree(sanitizer.toJson(
                changes.details(request, "PUT", "mcp_server", SERVER.toString(), null, true)));
        JsonNode diff = update.path("changes");

        // значение под именем заголовка и переменной — под правилом ключа, какое имя ни дай списку
        assertThat(diff.path("config.headers.X-Api-Key.value").asText()).isEqualTo("[redacted]");
        assertThat(diff.path("config.environment.DB_PASSWORD.value").asText()).isEqualTo("[redacted]");
        // действительно открытые значения читаются
        assertThat(diff.path("config.headers.X-Trace.value").path("old").asText()).isEqualTo("on");
        assertThat(diff.path("config.headers.X-Trace.value").path("new").asText()).isEqualTo("off");
        assertThat(update.toString()).doesNotContain("CANARY-");

        JsonNode created = objectMapper.readTree(sanitizer.toJson(
                changes.details(saved("POST"), "POST", "mcp_server", SERVER.toString(), null, true))).path("created");

        JsonNode headers = created.path("config.headers");
        JsonNode environment = created.path("config.environment");
        assertThat(headers.path("X-Api-Key").asText()).isEqualTo("[redacted]");
        assertThat(headers.path("Authorization").asText()).isEqualTo("[redacted]");
        assertThat(environment.path("DB_PASSWORD").asText()).isEqualTo("[redacted]");
        assertThat(environment.path("GITHUB_TOKEN").asText()).isEqualTo("[redacted]");
        assertThat(headers.path("X-Trace").path("value").asText()).isEqualTo("off");
        assertThat(headers.path("X-Trace").path("kind").asText()).isEqualTo("PLAIN");
        assertThat(environment.path("REGION").path("value").asText()).isEqualTo("eu");
        assertThat(created.toString()).doesNotContain("CANARY-").doesNotContain("secret_id");
    }

    @Test
    void serverAddressIsJournaledAsItsDestination() throws Exception {
        // токен в пути адреса и подпись в строке запроса
        String url = "https://r4bait.example/v1/r4Bpath_Tk3n/hook?sig=r4Bsig_S1g&pw=r4Bqpw_Q";
        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(remote("CANARY-HDR", "CANARY-ENV", "on", url)),
                Optional.of(remote("CANARY-HDR", "CANARY-ENV", "on", url.replace("Tk3n", "Tk3m"))));
        MockHttpServletRequest request = saved("PUT");

        changes.captureBefore(request, PATTERN);
        JsonNode replaced = objectMapper.readTree(sanitizer.toJson(
                changes.details(request, "PUT", "mcp_server", SERVER.toString(), null, true)));

        // путь той же длины: замена адреса видна только фактом
        assertThat(replaced.path("url_changed").asBoolean()).isTrue();
        assertThat(replaced.has("changes")).isFalse();
        assertThat(replaced.toString()).doesNotContain("r4B").doesNotContain("sig=");

        JsonNode created = objectMapper.readTree(sanitizer.toJson(
                changes.details(saved("POST"), "POST", "mcp_server", SERVER.toString(), null, true))).path("created");
        JsonNode connection = created.path("config.connection");

        assertThat(connection.path("scheme").asText()).isEqualTo("https");
        assertThat(connection.path("host").asText()).isEqualTo("r4bait.example");
        assertThat(connection.path("path_chars").asInt()).isEqualTo(21);
        assertThat(connection.path("has_query").asBoolean()).isTrue();
        // сам адрес — не содержимое журнала, даже с маскировкой: в пути бывает токен без формы секрета
        assertThat(connection.has("url")).isFalse();
        assertThat(connection.path("auth").path("type").asText()).isEqualTo("BEARER");
        assertThat(created.toString()).doesNotContain("r4B").doesNotContain("sig=");

        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(remote("CANARY-HDR", "CANARY-ENV", "on", url)),
                Optional.of(remote("CANARY-HDR", "CANARY-ENV", "on", "https://other.example/mcp")));
        MockHttpServletRequest moved = saved("PUT");

        changes.captureBefore(moved, PATTERN);
        JsonNode diff = objectMapper.readTree(sanitizer.toJson(
                changes.details(moved, "PUT", "mcp_server", SERVER.toString(), null, true))).path("changes");

        // смена места назначения читается по схеме, хосту и длине пути
        assertThat(diff.path("config.connection.host").path("old").asText()).isEqualTo("r4bait.example");
        assertThat(diff.path("config.connection.host").path("new").asText()).isEqualTo("other.example");
        assertThat(diff.path("config.connection.path_chars").path("new").asInt()).isEqualTo(4);
        assertThat(diff.path("config.connection.has_query").path("new").asBoolean()).isFalse();
    }

    @Test
    void deletionShowsTheRemovedValuesOnlyMasked() throws Exception {
        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(remote("CANARY-HDR-OLD", "CANARY-ENV-OLD", "on")),
                Optional.empty());
        MockHttpServletRequest request = saved("DELETE");

        changes.captureBefore(request, PATTERN);
        // сущность уже удалена: остаётся состояние до запроса
        String details = sanitizer.toJson(changes.details(request, "DELETE", "mcp_server", SERVER.toString(), null, true));

        assertThat(details).contains("\"deleted\":true").contains("\"X-Api-Key\":\"[redacted]\"").doesNotContain("CANARY-");
    }

    @Test
    void commandArgumentsAreJournaledAsTheirNumberAndAFactOfChange() throws Exception {
        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(local("CANARY-ARG-OLD", "-y", "server")),
                Optional.of(local("CANARY-ARG-NEW", "-y", "server")));
        MockHttpServletRequest request = saved("PUT");

        changes.captureBefore(request, PATTERN);
        JsonNode replaced = objectMapper.readTree(sanitizer.toJson(
                changes.details(request, "PUT", "mcp_server", SERVER.toString(), null, true)));

        // в аргументах бывает токен: число то же — виден только факт замены
        assertThat(replaced.path("args_changed").asBoolean()).isTrue();
        assertThat(replaced.has("changes")).isFalse();
        assertThat(replaced.toString()).doesNotContain("CANARY-").doesNotContain("--token");

        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(local("CANARY-ARG-NEW", "-y", "server")),
                Optional.of(local("CANARY-ARG-NEW", "-y", "server", "--verbose")));
        MockHttpServletRequest extended = saved("PUT");

        changes.captureBefore(extended, PATTERN);
        JsonNode added = objectMapper.readTree(sanitizer.toJson(
                changes.details(extended, "PUT", "mcp_server", SERVER.toString(), null, true)));

        assertThat(added.path("args_changed").asBoolean()).isTrue();
        assertThat(added.path("changes").path("config.connection.args_number").path("old").asInt()).isEqualTo(4);
        assertThat(added.path("changes").path("config.connection.args_number").path("new").asInt()).isEqualTo(5);
        assertThat(added.toString()).doesNotContain("CANARY-").doesNotContain("--token");

        JsonNode created = objectMapper.readTree(sanitizer.toJson(
                changes.details(saved("POST"), "POST", "mcp_server", SERVER.toString(), null, true))).path("created");

        assertThat(created.path("config.connection").path("command").asText()).isEqualTo("npx");
        assertThat(created.path("config.connection").path("args_number").asInt()).isEqualTo(5);
        assertThat(created.toString()).doesNotContain("CANARY-").doesNotContain("--token");
    }

    @Test
    void savingTheSameArgumentsIsNotAChange() {
        when(mcpServers.findById(SERVER)).thenReturn(Optional.of(local("CANARY-ARG-OLD", "server")),
                Optional.of(local("CANARY-ARG-OLD", "server")));
        MockHttpServletRequest request = saved("PUT");

        changes.captureBefore(request, PATTERN);

        assertThat(changes.details(request, "PUT", "mcp_server", SERVER.toString(), null, true)).isNull();
    }

    /** Запрос к серверу: состояние до снято, состояние после хранилище возвращает следующим. */
    private static MockHttpServletRequest saved(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/settings/mcp-servers/" + SERVER);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, PATTERN);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("id", SERVER.toString()));
        return request;
    }

    private static McpServerSettingEntity remote(String headerValue, String passwordValue, String trace) {
        return remote(headerValue, passwordValue, trace, "https://mcp.example/mcp");
    }

    private static McpServerSettingEntity remote(String headerValue, String passwordValue, String trace, String url) {
        return server("{\"server_name\":\"srv\",\"connection\":{\"type\":\"REMOTE_ENDPOINT\",\"url\":\"" + url + "\","
                + "\"auth\":{\"type\":\"BEARER\",\"token\":{\"kind\":\"PLAIN\",\"value\":\"CANARY-AUTH-PLAIN\"}}},"
                + "\"headers\":[{\"name\":\"X-Api-Key\",\"value\":{\"kind\":\"PLAIN\",\"value\":\"" + headerValue + "\"}},"
                + "{\"name\":\"Authorization\",\"value\":{\"kind\":\"SECRET\",\"secret_id\":\"33333333-3333-3333-3333-333333333333\"}},"
                + "{\"name\":\"X-Trace\",\"value\":{\"kind\":\"PLAIN\",\"value\":\"" + trace + "\"}}],"
                + "\"environment\":[{\"name\":\"DB_PASSWORD\",\"value\":{\"kind\":\"PLAIN\",\"value\":\"" + passwordValue + "\"}},"
                + "{\"name\":\"GITHUB_TOKEN\",\"value\":{\"kind\":\"PLAIN\",\"value\":\"CANARY-ENV-TOKEN\"}},"
                + "{\"name\":\"REGION\",\"value\":{\"kind\":\"PLAIN\",\"value\":\"eu\"}}]}", McpTransport.HTTP);
    }

    /** Локальная команда: первым аргументом идёт имя токена, за ним — остальные аргументы. */
    private static McpServerSettingEntity local(String... args) {
        String quoted = Stream.concat(Stream.of("--token"), Arrays.stream(args))
                .map(arg -> "\"" + arg + "\"").collect(Collectors.joining(","));
        return server("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\",\"args\":[" + quoted + "]}}",
                McpTransport.STDIO);
    }

    private static McpServerSettingEntity server(String config, McpTransport transport) {
        return McpServerSettingEntity.builder().id(SERVER).canonicalName("srv").description("d").enabled(true)
                .transport(transport).configJson(config).build();
    }
}

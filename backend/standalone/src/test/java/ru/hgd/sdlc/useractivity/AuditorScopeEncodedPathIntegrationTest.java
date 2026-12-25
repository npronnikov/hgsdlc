package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Область аудитора на настоящем контейнере: запрос с закодированным префиксом ({@code /%61pi/…})
 * маршрутизируется в тот же обработчик, что и {@code /api/…}, и область аудитора проверяется
 * по пути, который видит маршрутизация. Адрес в запросе отправляется ровно таким, как записан.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
@ActiveProfiles("test")
class AuditorScopeEncodedPathIntegrationTest {

    private static final String PASSWORD = "password123";

    @Value("${local.server.port}")
    int port;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newHttpClient();
    private String adminAuthorization;
    private String createdUserId;

    @AfterEach
    void removeAuditor() throws Exception {
        if (adminAuthorization != null && createdUserId != null) {
            call("DELETE", "/api/admin/users/" + createdUserId, adminAuthorization, null, null);
        }
    }

    @Test
    void encodedPrefixDoesNotTakeTheAuditorOutsideTheJournal() throws Exception {
        adminAuthorization = "Bearer " + token("admin", "admin");
        String auditorName = "scope." + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        HttpResponse<String> created = call("POST", "/api/admin/users", adminAuthorization, null,
                objectMapper.writeValueAsString(Map.of("username", auditorName, "display_name", "Scope auditor",
                        "password", PASSWORD, "global_role", "AUDITOR")));
        assertThat(created.statusCode()).as("create auditor: %s", created.body()).isIn(200, 201);
        createdUserId = objectMapper.readTree(created.body()).path("data").path("id").asText(null);
        String auditor = "Bearer " + token(auditorName, PASSWORD);

        // закодированный префикс ведёт в тот же обработчик, что и обычный: чужой раздел аудитору закрыт
        String[][] closed = {
                {"/%61pi/settings/runtime", "/api/settings/runtime"},
                {"/a%70i/settings/api-keys", "/api/settings/api-keys"},
                {"/%61%70%69/admin/users", "/api/admin/users"},
                {"/%61pi/app-logs/stream", "/api/app-logs/stream"},
        };
        for (String[] target : closed) {
            for (String spelled : target) {
                HttpResponse<String> reply = call("GET", spelled, auditor, target[0].endsWith("stream")
                        ? "text/event-stream" : null, null);
                assertThat(reply.statusCode()).as("GET %s", spelled).isEqualTo(403);
                assertThat(objectMapper.readTree(reply.body()).path("error").path("code").asText())
                        .as("GET %s", spelled).isEqualTo("forbidden");
            }
        }
        assertThat(call("POST", "/%61pi/assistant/conversations", auditor, null, "{\"context_key\":\"overview\"}").statusCode())
                .isEqualTo(403);
        assertThat(call("PATCH", "/%61pi/settings/user-activity/auth", auditor, null, "{\"enabled\":false}").statusCode())
                .isEqualTo(403);

        // журнал и вход открыты аудитору при любом написании префикса
        assertThat(call("GET", "/api/user-activity", auditor, null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/%61pi/user-activity", auditor, null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/%61pi/auth/me", auditor, null, null).statusCode()).isEqualTo(200);
    }

    private String token(String username, String password) throws Exception {
        HttpResponse<String> reply = call("POST", "/api/auth/login", null, null,
                objectMapper.writeValueAsString(Map.of("username", username, "password", password)));
        assertThat(reply.statusCode()).as("login %s", username).isEqualTo(200);
        JsonNode data = objectMapper.readTree(reply.body()).path("data");
        return data.path("token").asText();
    }

    private HttpResponse<String> call(String method, String target, String authorization, String accept, String body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + target));
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        if (accept != null) {
            builder.header("Accept", accept);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}

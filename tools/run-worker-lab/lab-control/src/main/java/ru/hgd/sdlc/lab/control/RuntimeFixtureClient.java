package ru.hgd.sdlc.lab.control;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Component
public class RuntimeFixtureClient {
    private static final String PROVIDER = "Run Worker Lab Local Git";
    private static final String PROJECT = "Run Worker Lab";
    private final RestClient client = RestClient.create();
    private String session;

    synchronized String token(URI address) {
        if (session == null) {
            var reply = client.post().uri(address.resolve("/api/auth/login")).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("username", "admin", "password", "admin")).retrieve().body(JsonNode.class);
            session = data(reply).path("token").asText();
            if (session.isBlank()) throw new IllegalStateException("Runtime login did not return a token");
        }
        return session;
    }

    synchronized void clearToken() { session = null; }

    URI awaitWorker(Supplier<URI> address) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        while (Instant.now().isBefore(deadline)) {
            URI current = address.get();
            if (current != null) {
                try {
                    if (get(current, "/api/worker").path("ready").asBoolean()) return current;
                } catch (RestClientException unavailable) {
                    clearToken();
                }
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("Worker did not become ready. See the worker log in the lab directory.");
    }

    void configure(URI address, Path labRoot, String agent) {
        String authorization = "Bearer " + token(address);
        client.put().uri(address.resolve("/api/settings/runtime")).header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("workspace_root", labRoot.resolve("workspace").toString(),
                        "coding_agent", "qwen", "agent_launch_command", agent, "ai_timeout_seconds", 180,
                        "disk_min_free_gb", 0, "agent_settings_json_enabled", false, "agent_login_shell_enabled", false,
                        "allow_parallel_runs", true))
                .retrieve().toBodilessEntity();
        JsonNode project = find(get(address, "/api/projects"), PROJECT);
        if (project != null) return;
        JsonNode provider = find(get(address, "/api/settings/scm-providers"), PROVIDER);
        if (provider == null) {
            String code = java.util.stream.StreamSupport.stream(get(address, "/api/settings/runtime").path("scm_providers").spliterator(), false)
                    .filter(option -> option.path("default_provider").asBoolean()).findFirst().orElseThrow().path("value").asText();
            provider = post(address, "/api/settings/scm-providers", Map.of("name", PROVIDER,
                    "scm_provider", code, "api_base_url", "http://127.0.0.1:9/api"));
        }
        var repos = List.of("app", "lib").stream().map(alias -> Map.of("alias", alias, "repo_url",
                labRoot.resolve("fixtures/" + alias + ".git").toUri().toString().replace("file:///", "file://127.0.0.1/"),
                "default_branch", "main")).toList();
        post(address, "/api/projects", Map.of("name", PROJECT, "scm_provider_id", provider.path("id").asText(), "repositories", repos));
    }

    JenkinsAdapter configureJenkins(URI worker, UUID projectId, URI jenkins, String secret) {
        String base = "/api/projects/" + projectId + "/external-gates/adapters";
        String name = "Run Worker Lab Jenkins";
        String yaml = """
                connection:
                  baseUrl: %s
                  username: lab
                job:
                  path: e2e/gate-job
                request:
                  parameters:
                    - name: HGSDLC_CALLBACK_URL
                      value: '${gate.callback_url}'
                      in: body
                """.formatted(jenkins);
        for (JsonNode candidate : get(worker, base)) {
            if (!name.equals(candidate.path("display_name").asText())
                    || !"jenkins".equals(candidate.path("provider_type").asText())) continue;
            String adapter = base + "/" + candidate.path("id").asText();
            client.put().uri(worker.resolve(adapter)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(worker))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("configYaml", yaml, "secretInput", secret, "status", "ACTIVE", "completion_mode", "callback"))
                    .retrieve().toBodilessEntity();
            return jenkinsAdapter(post(worker, adapter + "/callback-token/rotate", Map.of()));
        }
        return jenkinsAdapter(post(worker, base, Map.of(
                "providerType", "jenkins", "displayName", name, "configYaml", yaml, "secretInput", secret,
                "activate", true, "completion_mode", "callback", "completion_timeout_seconds", 300)));
    }

    private JenkinsAdapter jenkinsAdapter(JsonNode response) {
        String id = response.path("id").asText();
        String callbackToken = response.path("callback_token").asText();
        if (id.isBlank() || callbackToken.isBlank()) {
            throw new IllegalStateException("Lab Jenkins adapter did not return a callback token");
        }
        return new JenkinsAdapter(id, callbackToken);
    }

    record JenkinsAdapter(String id, String callbackToken) {}

    private JsonNode get(URI address, String path) {
        return data(client.get().uri(address.resolve(path)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(address))
                .retrieve().body(JsonNode.class));
    }

    private JsonNode post(URI address, String path, Map<String, ?> body) {
        return data(client.post().uri(address.resolve(path)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(address))
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class));
    }

    private JsonNode find(JsonNode rows, String name) {
        for (JsonNode candidate : rows) if (name.equals(candidate.path("name").asText())) return candidate;
        return null;
    }

    private JsonNode data(JsonNode reply) { return reply.has("data") ? reply.get("data") : reply; }
}

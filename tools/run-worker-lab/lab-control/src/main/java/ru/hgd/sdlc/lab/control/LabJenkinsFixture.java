package ru.hgd.sdlc.lab.control;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class LabJenkinsFixture {
    static final String CALLBACK_PATH = "/api/external-gates/callback/jenkins";
    private static final String ADMIN_HEADER = "X-Admin-Token";
    private final Path directory;
    private final RuntimeFixtureClient runtime;
    private final RestClient client;
    private final String secret = UUID.randomUUID().toString();
    private final String adminToken = UUID.randomUUID().toString();
    private final Map<UUID, RuntimeFixtureClient.JenkinsAdapter> adapters = new HashMap<>();
    private Process process;
    private URI address;

    LabJenkinsFixture(@Value("${laboratory.root}") Path root, RuntimeFixtureClient runtime) {
        this.directory = root.toAbsolutePath().resolve("jenkins");
        this.runtime = runtime;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    synchronized String adapterFor(URI worker, UUID project) throws IOException, InterruptedException {
        if (process == null || !process.isAlive()) start();
        return adapters.computeIfAbsent(project, id -> runtime.configureJenkins(worker, id, address, secret)).id();
    }

    enum Result { FAILURE, SUCCESS }

    ResponseEntity<byte[]> deliver(URI worker, UUID executionId, String adapterId, Result result) {
        Delivery delivery = completeBuild(executionId, adapterId, result);
        return client.post().uri(worker.resolve(CALLBACK_PATH))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + delivery.token())
                .header("X-HGSDLC-Event-Id", "jenkins-lab:" + executionId + ":" + delivery.number())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("gate_id", executionId, "build_number", delivery.number(), "build_url", delivery.buildUrl(),
                        "result", result.name(), "building", false))
                .exchange((request, response) -> ResponseEntity.status(response.getStatusCode())
                        .contentType(MediaType.APPLICATION_JSON).body(response.getBody().readAllBytes()));
    }

    private synchronized Delivery completeBuild(UUID executionId, String adapterId, Result result) {
        var adapter = adapters.values().stream().filter(candidate -> candidate.id().equals(adapterId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Этот Gate не использует Jenkins лаборатории."));
        JsonNode state = client.get().uri(address.resolve("/__admin/state")).header(ADMIN_HEADER, adminToken)
                .retrieve().body(JsonNode.class);
        JsonNode matched = null;
        for (JsonNode build : state.path("builds")) {
            if (!build.path("params").path("HGSDLC_CALLBACK_URL").asText().endsWith("/" + executionId)) continue;
            if (matched != null) {
                throw new IllegalArgumentException("Jenkins принял больше одного запуска сборки для этого Gate.");
            }
            matched = build;
        }
        if (matched == null) throw new IllegalArgumentException("Jenkins ещё не принял запуск этой сборки.");
        int number = matched.path("number").asInt();
        if (matched.path("building").asBoolean()) {
            client.post().uri(address.resolve("/__admin/builds/" + number + "/complete")).header(ADMIN_HEADER, adminToken)
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("mode", result.name().toLowerCase(Locale.ROOT)))
                    .retrieve().toBodilessEntity();
        } else if (!result.name().equals(matched.path("result").asText())) {
            throw new IllegalArgumentException("Jenkins уже завершил эту сборку с результатом " + matched.path("result").asText());
        }
        return new Delivery(number, state.path("jobUrl").asText() + number + "/", adapter.callbackToken());
    }

    private record Delivery(int number, String buildUrl, String token) {}

    private void start() throws IOException, InterruptedException {
        for (String file : new String[]{"launch.mjs", "jenkins-emulator/emulator.mjs", "lib/request-parameters.mjs"}) {
            Path target = directory.resolve(file);
            Files.createDirectories(target.getParent());
            try (var source = new ClassPathResource("jenkins/" + file).getInputStream()) {
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path log = directory.resolve("jenkins.log");
        var builder = new ProcessBuilder("node", directory.resolve("launch.mjs").toString())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("LAB_JENKINS_SECRET", secret);
        builder.environment().put("LAB_JENKINS_ADMIN", adminToken);
        adapters.clear();
        process = builder.start();
        Instant deadline = Instant.now().plusSeconds(10);
        while (process.isAlive() && Instant.now().isBefore(deadline)) {
            try (var lines = Files.lines(log)) {
                var endpoint = lines.filter(line -> line.startsWith("http://127.0.0.1:")).findFirst();
                if (endpoint.isPresent()) {
                    address = URI.create(endpoint.get());
                    return;
                }
            }
            Thread.sleep(100);
        }
        close();
        throw new IllegalStateException("Эмулятор Jenkins не запустился. См. " + log);
    }

    @PreDestroy
    synchronized void close() throws IOException, InterruptedException {
        if (process == null) return;
        try {
            process.getOutputStream().close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            process = null;
        }
    }
}

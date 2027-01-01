package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.mockito.ArgumentMatchers.eq;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1",
        "hgsdlc.application.role=api",
        "hgsdlc.worker.execution-profile-key=assistant-test"
})
class WorkerOwnerIoPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort int apiPort;

    @Test
    void splitApiKeepsHistoryWhenNoWorkerCanAcceptTheFirstTurn() throws Exception {
        String credential = "Bearer " + loginFresh("admin", "admin");
        UUID conversation = createConversation(credential);
        mockMvc.perform(post("/api/assistant/conversations/{id}/chat", conversation)
                        .header("Authorization", credential).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Check this project\"}"))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(post("/api/assistant/conversations/{id}/chat/stream", conversation)
                        .header("Authorization", credential)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_NDJSON, MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Check this project\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(request().asyncNotStarted())
                .andExpect(jsonPath("$.error.code").value("run_worker_unavailable"));
        mockMvc.perform(get("/api/assistant/conversations/{id}/messages", conversation).header("Authorization", credential))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/assistant/capabilities").header("Authorization", credential))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.proposals_enabled").value(false));
        mockMvc.perform(get("/api/assistant/events").header("Authorization", credential))
                .andExpect(status().isNoContent());
        assertThat(fixtureContext.getBeansOfType(AssistantAcpPort.class)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM assistant_chat_messages WHERE conversation_id = ?",
                Integer.class, conversation)).isZero();
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void splitForwardsAnEarlyChunkAndFencesDirectCallsToAStaleWorker() throws Exception {
        String credential = "Bearer " + loginFresh("admin", "admin");
        UUID conversation = createConversation(credential);
        var acp = mock(AssistantAcpPort.class);
        when(acp.tryAcquireUserTurn(anyString())).thenReturn(true);
        when(acp.acquire(anyString())).thenReturn(new TurnContext(null, true));
        var release = new CountDownLatch(1);
        when(acp.askStreaming(anyString(), anyString(), nullable(String.class), any())).thenAnswer(call -> {
            var listener = call.<AcpTurnListener>getArgument(3);
            listener.onMessage("Early chunk ".repeat(100));
            assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
            return "end_turn";
        });
        String requestBody = objectMapper.writeValueAsString(Map.of("message", "Inspect this project",
                "model", "selected-model"));
        Identity original;
        try (var worker = startWorker(acp)) {
            original = worker.identity();
            var workerModule = WorkerRunWorkspaceReadController.class.getProtectionDomain().getCodeSource();
            assertThat(AssistantTurnExecution.class.getProtectionDomain().getCodeSource())
                    .isEqualTo(AssistantChatService.class.getProtectionDomain().getCodeSource())
                    .isNotEqualTo(workerModule);
            var mappings = worker.context().getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            assertThat(mappings.getHandlerMethods().entrySet())
                    .filteredOn(mapping -> mapping.getKey().getPatternValues()
                            .contains("/internal/worker/assistant/conversations/{id}/stream"))
                    .singleElement().satisfies(mapping -> assertThat(mapping.getValue().getBeanType()
                            .getProtectionDomain().getCodeSource()).isEqualTo(workerModule));
            var mvc = mockMvc.perform(post("/api/assistant/conversations/{id}/chat/stream", conversation)
                            .header("Authorization", credential).header("Idempotency-Key", "forwarded-stream")
                            .contentType(MediaType.APPLICATION_JSON).content(requestBody))
                    .andExpect(request().asyncStarted()).andReturn();
            try {
                await().atMost(Duration.ofSeconds(8))
                        .untilAsserted(() -> assertThat(mvc.getResponse().getContentAsString()).contains("Early chunk"));
            } finally {
                release.countDown();
            }
            mvc.getAsyncResult(30_000L);
            mockMvc.perform(asyncDispatch(mvc)).andExpect(status().isOk());
            verify(acp).askStreaming(eq(conversation.toString()), anyString(), eq("selected-model"), any());
            assertThat(mvc.getResponse().getContentAsString()).contains("\"type\":\"done\"");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT worker_id FROM assistant_conversations WHERE id = ?
                    """, String.class, conversation)).isEqualTo(worker.identity().workerId());

            var contradictory = objectMapper.writeValueAsString(Map.of("message", "Switch context",
                    "entity_ids", List.of(Map.of("type", "RUN", "id", UUID.randomUUID()))));
            mockMvc.perform(post("/api/assistant/conversations/{id}/chat", conversation)
                            .header("Authorization", credential).contentType(MediaType.APPLICATION_JSON).content(contradictory))
                    .andExpect(status().isConflict());

            var stale = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + worker.port()
                            + "/internal/worker/assistant/conversations/" + conversation + "/stream"))
                    .header("Authorization", credential).header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                            "workerId", worker.identity().workerId(), "incarnationId", UUID.randomUUID(),
                            "context", Map.of("message", "Stale request"))))).build();
            try (var http = HttpClient.newHttpClient()) {
                assertThat(http.send(stale, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(503);
            }
            when(acp.tryAcquireUserTurn(anyString())).thenReturn(false);
            mockMvc.perform(post("/api/assistant/conversations/{id}/chat", conversation)
                            .header("Authorization", credential).contentType(MediaType.APPLICATION_JSON).content(requestBody))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.code").value("ACP_ASSISTANT_BUSY"))
                    .andExpect(header().string("Retry-After", "2"));
            when(acp.tryAcquireUserTurn(anyString())).thenReturn(true);
            twoFirstTurnsCanBindOnlyOneRun(credential, worker.identity(), acp);
            canRetryFailedTurnWithoutDuplicatingTheUserMessage(credential, acp);
            disconnectCancelsTheOwnersActiveTurn(credential, acp);
            assertThat(fixtureContext.getBeansOfType(AssistantAcpPort.class)).isEmpty();
        } finally {
            release.countDown();
        }

        mockMvc.perform(get("/api/assistant/conversations/{id}/messages", conversation).header("Authorization", credential))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[1].role").value("agent"));
        var replacementAcp = mock(AssistantAcpPort.class);
        try (var replacement = startWorker(replacementAcp)) {
            assertThat(replacement.identity().workerId()).isEqualTo(original.workerId());
            assertThat(replacement.identity().incarnationId()).isNotEqualTo(original.incarnationId());
            mockMvc.perform(post("/api/assistant/conversations/{id}/chat", conversation)
                            .header("Authorization", credential).header("Idempotency-Key", "forwarded-stream")
                            .contentType(MediaType.APPLICATION_JSON).content(requestBody))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.reply").value("Early chunk ".repeat(100).trim()));
            verifyNoInteractions(replacementAcp);
            mockMvc.perform(delete("/api/assistant/conversations/{id}", conversation)
                            .header("Authorization", credential)).andExpect(status().isNoContent());
            mockMvc.perform(get("/api/assistant/conversations/{id}/messages", conversation)
                            .header("Authorization", credential)).andExpect(status().isNotFound());
        }
    }

    private void twoFirstTurnsCanBindOnlyOneRun(String credential, Identity owner, AssistantAcpPort acp)
            throws Exception {
        UUID conversation = createConversation(credential);
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        var first = seedRun(project.getId(), owner.workerId());
        var second = seedRun(project.getId(), owner.workerId());
        when(acp.ask(anyString(), anyString(), nullable(String.class))).thenReturn("Owner response");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = executor.submit(() -> triggerForRun(start, credential, conversation, first));
            var two = executor.submit(() -> triggerForRun(start, credential, conversation, second));
            start.countDown();
            int firstStatus = one.get(20, TimeUnit.SECONDS);
            int secondStatus = two.get(20, TimeUnit.SECONDS);
            assertThat(List.of(firstStatus, secondStatus)).containsExactlyInAnyOrder(200, 409);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT bound_run_id FROM assistant_conversations WHERE id = ?
                    """, UUID.class, conversation)).isEqualTo(firstStatus == 200 ? first : second);
        }
        verify(acp, times(1)).ask(eq(conversation.toString()), anyString(),
                nullable(String.class));
    }

    private int triggerForRun(CountDownLatch start, String credential, UUID conversation, UUID runId) throws Exception {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        String body = objectMapper.writeValueAsString(Map.of("message", "Inspect this Run",
                "entity_ids", List.of(Map.of("type", "RUN", "id", runId.toString()))));
        return mockMvc.perform(post("/api/assistant/conversations/{id}/chat", conversation)
                        .header("Authorization", credential).contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void apiKeyWithoutWorkspaceReadsOwnedLogAndRevocationStopsTheNextRead() throws Exception {
        loginFresh("admin", "admin");
        var calls = fixtureContext.getBean(WorkerHttpClient.class);
        var keys = fixtureContext.getBean(ApiKeyCommandUseCase.class);
        var user = userRepository.findByUsername("admin").orElseThrow();
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        var issued = keys.createApiKey("log-reader", java.time.Instant.now().plusSeconds(120),
                java.util.Set.of(project.getId().toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, user.getId()));
        try (var worker = startWorker(mock(AssistantAcpPort.class), "owner-read-0")) {
            var run = seedRun(project.getId(), worker.identity().workerId());
            var root = tempDir.resolve(worker.identity().workerId()).resolve("runs").resolve(run.toString());
            jdbcTemplate.update("UPDATE runs SET workspace_root=? WHERE id=?", root.toString(), run);
            var attempt = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                    VALUES (?, ?, 'build', 'command', 1, 'SUCCEEDED', now())
                    """, attempt, run);
            var folder = Files.createDirectories(root.resolve(".hgsdlc/nodes/build/attempt-1"));
            Files.writeString(folder.resolve("command.stdout.log"), "worker trace");
            var url = "http://127.0.0.1:" + worker.port() + "/internal/worker/runs/" + run + "/node-log";
            var direct = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                    .header("X-User-Id", user.getId().toString())
                    .header("Authorization", "ApiKey " + issued.plaintext())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                            "worker_id", worker.identity().workerId(), "incarnation_id", worker.identity().incarnationId(),
                            "item_id", attempt, "actor_user_id", user.getId())))).build();
            assertThat(HttpClient.newHttpClient().send(direct, HttpResponse.BodyHandlers.discarding()).statusCode())
                    .isIn(401, 403);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new UsernamePasswordAuthenticationToken(
                    new ApiKeyPrincipal(issued.key()), null, List.of()));
            SecurityContextHolder.setContext(context);
            try {
                assertThat(calls.readNodeLog(run, attempt, 0, NodeLogSource.STDOUT, null).content()).isEqualTo("worker trace");
                keys.revokeApiKey(issued.key().getId());
                assertThatThrownBy(() -> calls.readNodeLog(run, attempt, 0, NodeLogSource.STDOUT, null))
                        .isInstanceOf(AccessDeniedException.class);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    @Test
    void splitArtifactUsesTheAssignedWorkspaceForBothWebAndApiKeyAndChecksTheGateAgain() throws Exception {
        String bearer = "Bearer " + loginFresh("admin", "admin");
        var queries = fixtureContext.getBean(RunOwnerDataQueryUseCase.class);
        var keys = fixtureContext.getBean(ApiKeyCommandUseCase.class);
        var user = userRepository.findByUsername("admin").orElseThrow();
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        var issued = keys.createApiKey("report-reader", java.time.Instant.now().plusSeconds(120),
                java.util.Set.of(project.getId().toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, user.getId()));
        try (var worker = startWorker(mock(AssistantAcpPort.class), "delivery-1");
             var other = startWorker(mock(AssistantAcpPort.class), "delivery-2")) {
            UUID run = seedRun(project.getId(), worker.identity().workerId());
            var root = tempDir.resolve(worker.identity().workerId()).toRealPath().resolve("runs").resolve(run.toString());
            var scope = ".hgsdlc/nodes/build/attempt-1/report.bin";
            var report = root.resolve(scope);
            Files.createDirectories(report.getParent());
            byte[] binary = new byte[512_001];
            new java.util.Random(99).nextBytes(binary);
            Files.write(report, binary);
            assertThat(tempDir.resolve(other.identity().workerId()).resolve("runs").resolve(run.toString()).resolve(scope))
                    .doesNotExist();
            UUID attempt = UUID.randomUUID();
            UUID approval = UUID.randomUUID();
            UUID gate = UUID.randomUUID();
            UUID version = UUID.randomUUID();
            jdbcTemplate.update("""
                    UPDATE runs SET workspace_root=?,status='WAITING_GATE',current_node_id='approval',
                        launch_params_json='{"human_approval_contract":"role_review_v1"}' WHERE id=?
                    """, root.toString(), run);
            jdbcTemplate.update("""
                    INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                    VALUES (?, ?, 'build', 'command', 1, 'SUCCEEDED', now()),
                           (?, ?, 'approval', 'human_approval', 1, 'WAITING_GATE', now())
                    """, attempt, run, approval, run);
            jdbcTemplate.update("""
                    INSERT INTO artifact_versions(id, run_id, node_id, artifact_key, node_execution_id,
                        path, scope, kind, checksum, size_bytes, version_no, created_at)
                    VALUES (?, ?, 'build', 'report', ?, ?, 'RUN', 'PRODUCED', ?, ?, 1, now() - INTERVAL '1 second')
                    """, version, run, attempt, report.toString(), ChecksumUtil.sha256(binary), binary.length);
            jdbcTemplate.update("""
                    INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,assignee_role,
                        payload_json,opened_at,resource_version)
                    VALUES (?, ?, ?, 'approval','HUMAN_APPROVAL', 'AWAITING_ASSIGNEE_DECISION', 'DEV', ?, now(), 2)
                    """, gate, run, approval, objectMapper.writeValueAsString(Map.of("input_artifact_key", "report",
                            "human_approval_contract", "role_review_v1", "input_artifact_version_id", version,
                            "input_artifact_path", report.toString())));
            try (var web = queries.openArtifactDownload(run, gate, version, 2, user, bearer)) {
                assertThat(web.filename()).isEqualTo("report.bin");
                assertThat(web.size()).isEqualTo(binary.length);
                assertThat(ChecksumUtil.sha256(web.stream().readAllBytes())).isEqualTo(ChecksumUtil.sha256(binary));
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new UsernamePasswordAuthenticationToken(
                    new ApiKeyPrincipal(issued.key()), null, List.of()));
            SecurityContextHolder.setContext(context);
            try {
                try (var key = queries.openArtifactDownload(run, gate, version, 2, user, null)) {
                    assertThat(ChecksumUtil.sha256(key.stream().readAllBytes())).isEqualTo(ChecksumUtil.sha256(binary));
                }
                Files.writeString(report, "replacement");
                assertThatThrownBy(() -> queries.openArtifactDownload(run, gate, version, 2, user, null))
                        .isInstanceOf(ArtifactDownload.Failure.class).hasMessage("ARTIFACT_VERSION_MISMATCH");
                jdbcTemplate.update("UPDATE gate_instances SET closed_at = now(), resource_version = 3 WHERE id=?", gate);
                assertThatThrownBy(() -> queries.openArtifactDownload(run, gate, version, 2, user, null))
                        .isInstanceOf(ArtifactDownload.Failure.class).hasMessage("GATE_VERSION_CONFLICT");
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    private UUID seedRun(UUID projectId, String workerId) {
        UUID runId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','admin',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, runId, projectId, "assistant-" + runId, tempDir.resolve(runId.toString()).toString(), workerId);
        return runId;
    }

    private void canRetryFailedTurnWithoutDuplicatingTheUserMessage(String credential, AssistantAcpPort acp)
            throws Exception {
        UUID conversation = createConversation(credential);
        when(acp.ask(eq(conversation.toString()), anyString(), nullable(String.class)))
                .thenThrow(new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Simulated turn failure"))
                .thenReturn("Recovered answer");
        var turn = post("/api/assistant/conversations/{id}/chat", conversation)
                .header("Authorization", credential).header("Idempotency-Key", "failure-retry")
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"Same question\"}");
        mockMvc.perform(turn).andExpect(status().isServiceUnavailable());
        mockMvc.perform(turn).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reply").value("Recovered answer"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM assistant_chat_messages WHERE conversation_id = ? AND role = 'user'
                """, Integer.class, conversation)).isEqualTo(1);
    }

    private void disconnectCancelsTheOwnersActiveTurn(String credential, AssistantAcpPort acp) throws Exception {
        UUID conversation = createConversation(credential);
        String session = conversation.toString();
        var cancelled = new CountDownLatch(1);
        doAnswer(call -> {
            cancelled.countDown();
            return null;
        }).when(acp).cancel(session);
        when(acp.askStreaming(eq(session), anyString(), nullable(String.class), any())).thenAnswer(call -> {
            AcpTurnListener listener = call.getArgument(3);
            String piece = "Partial answer ".repeat(512);
            for (int attempt = 0; attempt < 160 && cancelled.getCount() > 0; attempt++) {
                listener.onMessage(piece);
                cancelled.await(25, TimeUnit.MILLISECONDS);
            }
            return "end_turn";
        });
        var turn = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + apiPort
                        + "/api/assistant/conversations/" + conversation + "/chat/stream"))
                .timeout(Duration.ofSeconds(15)).header("Authorization", credential)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"Test disconnect\"}")).build();
        try (var http = HttpClient.newHttpClient()) {
            var response = http.send(turn, HttpResponse.BodyHandlers.ofInputStream());
            try (var input = response.body()) {
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(new String(input.readNBytes(512), java.nio.charset.StandardCharsets.UTF_8))
                        .contains("Partial answer");
            }
        }
        assertThat(cancelled.await(15, TimeUnit.SECONDS)).isTrue();
        verify(acp, times(1)).cancel(session);
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
            var history = jdbcTemplate.queryForList("""
                    SELECT content FROM assistant_chat_messages WHERE conversation_id = ? AND role = 'agent'
                    """, String.class, conversation);
            assertThat(history).hasSize(1);
            assertThat(history.getFirst()).contains("Partial answer").contains(AssistantStreamHandler.INTERRUPTED_NOTE);
        });
    }

    private UUID createConversation(String credential) throws Exception {
        var created = mockMvc.perform(post("/api/assistant/conversations").header("Authorization", credential))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(created).path("data").path("id").asText());
    }

    private WorkerNode startWorker(AssistantAcpPort acp) throws Exception {
        return startWorker(acp, "assistant-test-0");
    }

    private WorkerNode startWorker(AssistantAcpPort acp, String name) throws Exception {
        var root = Files.createDirectories(tempDir.resolve(name)).toRealPath();
        var marker = root.resolve(".hgsdlc-volume-id");
        if (!Files.exists(marker)) {
            Files.writeString(marker, UUID.randomUUID().toString());
        }
        UUID volume = UUID.fromString(Files.readString(marker));
        var identity = new Identity(name, UUID.randomUUID());
        var lease = WorkerWorkspaceLease.acquire(root, volume, name);
        ConfigurableApplicationContext worker = null;
        try {
            var mapper = new ObjectMapper();
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, name, mapper);
            var platform = OS.MAC.isCurrentOs() ? new MacOsProcessGroups(tickets)
                    : LinuxSubreaperProcessLauncher.open(StandaloneTestEnvironment.standaloneSupervisor(root),
                            root.resolve("control"), tickets, mapper);
            var processes = new WorkerRunProcesses(lease, volume, identity,
                    new ManagedProcessController(tickets, platform));
            var resources = new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            int port;
            try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                port = socket.getLocalPort();
            }
            worker = StandaloneTestEnvironment.application(WorkerApplication.class)
                    .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                        var definitions = (BeanDefinitionRegistry) beans;
                        definitions.removeBeanDefinition("workerProcessResources");
                        beans.registerSingleton("workerProcessResources", resources);
                        definitions.removeBeanDefinition(AssistantAcpAdapter.class.getName());
                        beans.registerSingleton(AssistantAcpAdapter.class.getName(), acp);
                    }))
                    .run("--server.address=127.0.0.1", "--server.port=" + port,
                            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                            "--spring.datasource.username=" + POSTGRES.getUsername(),
                            "--spring.datasource.password=" + POSTGRES.getPassword(),
                            "--spring.jmx.enabled=false", "--hgsdlc.application.role=worker",
                            "--hgsdlc.worker.execution-profile-key=assistant-test",
                            "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port);
            assertThat(worker.getBean(WorkerRegistrationSession.class).acceptsWork()).isTrue();
            return new WorkerNode(worker, identity, port, lease);
        } catch (Exception | Error failure) {
            if (worker != null) {
                worker.close();
            }
            lease.close();
            throw failure;
        }
    }

    private record WorkerNode(ConfigurableApplicationContext context, Identity identity, int port,
                              WorkerWorkspaceLease lease) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                context.close();
            } finally {
                lease.close();
            }
        }
    }
}

package ru.hgd.sdlc.bootstrap.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class ApiGateCommandHttpTest {
    /** Один контейнер на класс; сценарий получает свою пустую базу в нём при запуске приложения. */
    @Container
    static final PostgreSQLContainer<?> database = new PostgreSQLContainer<>("postgres:16-alpine");
    private static int databases;

    private static final String APPROVAL_MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";

    @Test
    void gateHistoryRemainsReadableOfflineAndAskUsesTheAuthenticatedOwner() throws Exception {
        try (var context = startApi()) {
            UUID runId = UUID.randomUUID();
            UUID gateId = UUID.randomUUID();
            createInputGate(context, runId, gateId);
            UUID conversationId = addChat(context, gateId);
            var chats = context.getBean(GateChatStore.class);
            UUID userId = context.getBean(UserRepository.class).findByUsername("gate_test_admin").orElseThrow().getId();
            String savedKey = UUID.randomUUID().toString();
            assertThat(chats.acceptQuestion(conversationId, userId, "Earlier question", savedKey)).isEmpty();
            chats.recordAnswer(conversationId, "Persisted owner reply", savedKey, false);
            var mapper = context.getBean(ObjectMapper.class);
            var http = new TestRestTemplate();
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            String gate = base + "/api/gates/" + gateId;
            var headers = login(http, mapper, base, "gate_test_admin", UUID.randomUUID().toString());
            assertThat(http.getForEntity(gate + "/chat", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            var history = get(http, mapper, gate + "/chat", headers);
            assertThat(history.at("/0/content").asText()).isEqualTo("Earlier question");
            assertThat(history.at("/1/content").asText()).isEqualTo("Persisted owner reply");
            assertThat(history.at("/1/conversation_id").asText()).isEqualTo(conversationId.toString());

            var workers = context.getBean(WorkerRegistryRepository.class);
            var identity = workers.findByWorkerId("gate-test-worker").orElseThrow().registration().identity();
            var requests = new LinkedBlockingQueue<JsonNode>();
            var credentials = new LinkedBlockingQueue<String>();
            String streamBody = """
                    {"type":"message","data":"Owner streamed reply"}
                    {"type":"done","data":{"stop_reason":"end_turn"}}
                    """;
            var owner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            owner.createContext("/internal/worker/runs/" + runId + "/gates/" + gateId + "/", request -> {
                try (request) {
                    credentials.add(request.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
                    requests.add(mapper.readTree(request.getRequestBody()));
                    String path = request.getRequestURI().getPath();
                    byte[] body;
                    String contentType;
                    if (path.endsWith("/stream")) {
                        body = streamBody.getBytes(StandardCharsets.UTF_8);
                        contentType = MediaType.APPLICATION_NDJSON_VALUE;
                    } else {
                        body = mapper.writeValueAsBytes(switch (path.substring(path.lastIndexOf('/') + 1)) {
                            case "models" -> new GateChatModelStateResult(List.of(), "model");
                            case "preview" -> new GatePromptPreview("Owner preview");
                            case "ask" -> new GateAskResult("Owner answer");
                            default -> throw new AssertionError("Unexpected Gate operation " + path);
                        });
                        contentType = MediaType.APPLICATION_JSON_VALUE;
                    }
                    request.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, contentType);
                    request.sendResponseHeaders(200, body.length);
                    request.getResponseBody().write(body);
                }
            });
            owner.start();
            try {
                bringWorkerOnline(context, owner);
                var models = get(http, mapper, gate + "/chat/models", headers);
                assertThat(models.path("dedicated_session").asBoolean()).isTrue();
                assertThat(models.path("current_model_id").asText()).isEqualTo("model");
                assertThat(models.has("session_id")).isFalse();
                String body = """
                        {"question":"Explain this gate","selected_diff":"+change","conversation_id":"%s"}
                        """.formatted(conversationId);
                var preview = http.postForEntity(gate + "/chat/preview", new HttpEntity<>(body, headers), String.class);
                assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(mapper.readTree(preview.getBody()).at("/data/prompt").asText()).isEqualTo("Owner preview");
                String askKey = UUID.randomUUID().toString();
                headers.set("Idempotency-Key", askKey);
                var response = http.postForEntity(gate + "/ask", new HttpEntity<>(body, headers), String.class);
                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(mapper.readTree(response.getBody()).at("/data/answer").asText()).isEqualTo("Owner answer");
                String streamKey = UUID.randomUUID().toString();
                headers.set("Idempotency-Key", streamKey);
                var stream = http.postForEntity(gate + "/ask/stream", new HttpEntity<>(body, headers), String.class);
                assertThat(stream.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(stream.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_NDJSON);
                assertThat(stream.getBody()).isEqualTo(streamBody);
                assertThat(credentials).containsExactlyElementsOf(java.util.Collections.nCopies(4, headers.getFirst(HttpHeaders.AUTHORIZATION)));
                assertThat(requests).hasSize(4).allSatisfy(payload -> {
                    assertThat(payload.path("worker_id").asText()).isEqualTo(identity.workerId());
                    assertThat(payload.path("incarnation_id").asText()).isEqualTo(identity.incarnationId().toString());
                    assertThat(payload.has("session_id")).isFalse();
                });
                assertThat(requests.stream().filter(payload -> payload.has("question")))
                        .hasSize(3).allSatisfy(payload -> {
                            assertThat(payload.path("question").asText()).isEqualTo("Explain this gate");
                            assertThat(payload.path("selected_diff").asText()).isEqualTo("+change");
                            assertThat(payload.path("conversation_id").asText()).isEqualTo(conversationId.toString());
                        });
                assertThat(requests.stream().filter(payload -> payload.hasNonNull("idempotency_key"))
                        .map(payload -> payload.path("idempotency_key").asText())).containsExactly(askKey, streamKey);
            } finally {
                owner.stop(0);
            }
        }
    }

    @Test
    void takeoverStartAndReturnRecoverTheirCommittedReceiptsAfterAnAmbiguousOwnerReply() throws Exception {
        try (var context = startApi()) {
            UUID runId = UUID.randomUUID();
            UUID gateId = UUID.randomUUID();
            long version = createGate(context, runId, gateId, "review", NodeKind.HUMAN_APPROVAL, GateKind.HUMAN_APPROVAL,
                    GateStatus.AWAITING_ASSIGNEE_DECISION, "DEV", "{\"nodes\":[]}", null, "{}");
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            String path = base + "/api/gates/" + gateId + "/takeover";
            var headers = login(http, mapper, base, "gate_test_admin", UUID.randomUUID().toString());
            var gates = context.getBean(ExecutionGateInstanceRepository.class);
            var runs = context.getBean(ExecutionRunRepository.class);
            var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var firstRequest = new AtomicReference<String>();
            var owner = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            owner.createContext("/internal/worker/runs/" + runId + "/takeover-", request -> {
                try (request) {
                    assertThat(request.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION))
                            .isEqualTo(headers.getFirst(HttpHeaders.AUTHORIZATION));
                    var payload = mapper.readTree(request.getRequestBody());
                    assertThat(payload.path("gate_id").asText()).isEqualTo(gateId.toString());
                    var command = payload.path("command");
                    String key = command.path("ownerRequestId").asText();
                    UUID.fromString(key);
                    boolean start = request.getRequestURI().getPath().endsWith("takeover-start");
                    transactions.executeWithoutResult(status -> {
                        var gate = gates.findById(gateId).orElseThrow();
                        assertThat(command.path("expectedGateVersion").asLong()).isEqualTo(gate.getResourceVersion());
                        var run = runs.findById(runId).orElseThrow();
                        var receipt = new java.util.LinkedHashMap<String, Object>();
                        receipt.put("takeover", Map.of("origin_approval_phase", "AWAITING_ASSIGNEE_DECISION"));
                        if (start) {
                            firstRequest.set(key);
                            receipt.put("takeover_session_id", key);
                            receipt.put("takeover_started_by", "gate_test_admin");
                            gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
                            run.setStatus(RunStatus.HUMAN_TAKEOVER);
                        } else {
                            assertThat(command.path("completionMode").asText()).isEqualTo("RETURN_TO_GATE");
                            receipt.put("takeover_session_id", firstRequest.get());
                            receipt.put("takeover_completion_request_id", key);
                            receipt.put("takeover_completed_by", "gate_test_admin");
                            receipt.put("takeover_completion_mode", "return_to_gate");
                            gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
                            run.setStatus(RunStatus.WAITING_GATE);
                        }
                        gate.setPayloadJson(mapper.valueToTree(receipt).toString());
                        gates.save(gate);
                        runs.save(run);
                    });
                    request.sendResponseHeaders(503, -1);
                }
            });
            owner.start();
            try {
                bringWorkerOnline(context, owner);
                String body = "{\"expected_gate_version\":%d,\"takeover_mode\":\"local\"}".formatted(version);
                var started = post(http, mapper, path + "/start", headers, UUID.randomUUID().toString(), body, HttpStatus.OK);
                assertThat(started.path("next_run_status").asText()).isEqualTo("human_takeover");
                assertThat(started.path("resource_version").asLong()).isEqualTo(version + 1);
                String complete = "{\"expected_gate_version\":%d,\"completion_mode\":\"return_to_gate\"}".formatted(version + 1);
                var returned = post(http, mapper, path + "/continue", headers, UUID.randomUUID().toString(), complete, HttpStatus.OK);
                assertThat(returned.path("next_run_status").asText()).isEqualTo("waiting_gate");
                assertThat(returned.path("completion_mode").asText()).isEqualTo("return_to_gate");
                assertThat(returned.path("resource_version").asLong()).isEqualTo(version + 2);
            } finally {
                owner.stop(0);
            }
        }
    }

    private static void bringWorkerOnline(ServletWebServerApplicationContext context, HttpServer owner) throws Exception {
        var workers = context.getBean(WorkerRegistryRepository.class);
        var identity = workers.findByWorkerId("gate-test-worker").orElseThrow().registration().identity();
        try (var connection = context.getBean(DataSource.class).getConnection();
                var update = connection.prepareStatement("UPDATE run_workers SET endpoint_uri = ? WHERE worker_id = ?")) {
            update.setString(1, "http://127.0.0.1:" + owner.getAddress().getPort());
            update.setString(2, identity.workerId());
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
        assertThat(workers.recordSettingsApplied(identity, 0, 1)).isTrue();
        assertThat(workers.markReady(identity, 0)).isTrue();
        context.getBean(WorkerRouteDirectory.class).refresh();
    }

    @Test
    void clarificationAnswerChecksAssigneeAndReplaysOneDurableQueuedDecision() throws Exception {
        try (var context = startApi()) {
            UUID runId = UUID.randomUUID();
            UUID gateId = UUID.randomUUID();
            createGate(context, runId, gateId, "build", NodeKind.AI, GateKind.AI_CLARIFICATION,
                    GateStatus.AWAITING_INPUT, "DEV", """
                            {"nodes":[{"id":"build","node_kind":"ai","clarification":{"enabled":true,"assignee":"DEV"}}]}
                            """, null, """
                            {"original_form":{"kind":"human-form","version":"1","title":"Choose scope",
                             "fields":[{"id":"scope","type":"text","label":"Scope","required":true,"value":null}]},
                             "summary":{"status":"needs_input","step_id":"build","attempt":1}}
                            """);
            var gates = context.getBean(ExecutionGateInstanceRepository.class);
            var gate = gates.findById(gateId).orElseThrow();
            gate.setClarificationTurn(1);
            long version = gates.save(gate).getResourceVersion();
            var attempts = context.getBean(ExecutionNodeExecutionRepository.class);
            var attempt = attempts.findById(gate.getNodeExecutionId()).orElseThrow();
            attempt.setAgentSessionId("clarification-owner-session");
            attempts.save(attempt);

            var mapper = context.getBean(ObjectMapper.class);
            var http = new TestRestTemplate();
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            String path = base + "/api/gates/" + gateId;
            String key = UUID.randomUUID().toString();
            var admin = login(http, mapper, base, "gate_test_admin", key);
            var reviewer = login(http, mapper, base, "gate_test_qa", key);
            var initial = get(http, mapper, path + "/clarification", admin);
            assertThat(initial.path("can_answer").asBoolean()).isTrue();
            assertThat(initial.path("gate_version").asLong()).isEqualTo(version);
            assertThat(initial.at("/original_form/fields/0/value").isNull()).isTrue();
            assertThat(get(http, mapper, path + "/clarification", reviewer).path("can_answer").asBoolean()).isFalse();
            post(http, mapper, base + "/api/runtime/gates/" + gateId + "/request-rework", admin, key,
                    "{\"expected_gate_version\":%d}".formatted(version), HttpStatus.BAD_REQUEST);
            String answer = """
                    {"expected_gate_version":%d,"request_id":"%s","answers":{"scope":"API only"}}
                    """.formatted(version, key);
            post(http, mapper, path + "/answer-clarification", reviewer, key, answer, HttpStatus.FORBIDDEN);
            var accepted = post(http, mapper, path + "/answer-clarification", admin, key, answer, HttpStatus.OK);
            assertThat(accepted.path("run_status").asText()).isEqualTo("queued");
            assertThat(post(http, mapper, path + "/answer-clarification", admin, key, answer, HttpStatus.OK)).isEqualTo(accepted);
            post(http, mapper, path + "/answer-clarification", admin, key,
                    answer.replace("API only", "Changed answer"), HttpStatus.CONFLICT);
            var filled = get(http, mapper, path + "/clarification", admin);
            assertThat(filled.at("/filled_form/fields/0/value").asText()).isEqualTo("API only");
            assertThat(filled.path("continuation_queued").asBoolean()).isTrue();
            var queued = context.getBean(ExecutionRunRepository.class).findById(runId).orElseThrow();
            assertThat(queued.getQueuedGateId()).isEqualTo(gateId);
            assertThat(queued.getQueuedReason()).isEqualTo("ai_clarification");
        }
    }

    @Test
    void submitInputChecksAccessAndReplaysOnePersistedCommand() throws Exception {
        try (var context = startApi()) {
            UUID runId = UUID.randomUUID();
            UUID gateId = UUID.randomUUID();
            long gateVersion = createInputGate(context, runId, gateId);
            UUID conversationId = addChat(context, gateId);
            var mapper = context.getBean(ObjectMapper.class);
            var http = new TestRestTemplate();
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            String endpoint = base + "/api/gates/" + gateId + "/submit-input";
            String key = UUID.randomUUID().toString();
            String body = """
                    {"expected_gate_version":%d,"comment":"Approved input",
                     "artifacts":[{"artifact_key":"answer","path":"answer.txt","scope":"run","content_base64":"YW5zd2Vy"}]}
                    """.formatted(gateVersion);
            var unauthorized = login(http, mapper, base, "gate_test_qa", key);
            var admin = login(http, mapper, base, "gate_test_admin", key);
            String gates = base + "/api/runs/" + runId + "/gates";
            String inbox = base + "/api/gates/inbox";
            String permissions = base + "/api/runtime/gates/" + gateId + "/permissions";
            var listed = get(http, mapper, gates, admin).get(0);
            assertThat(listed.path("gate_id").asText()).isEqualTo(gateId.toString());
            assertThat(listed.path("chat_conversation_id").asText()).isEqualTo(conversationId.toString());
            assertThat(listed.path("chat_title").asText()).isEqualTo("Gate fixture chat");
            assertThat(get(http, mapper, gates + "/current", admin).path("gate_id").asText()).isEqualTo(gateId.toString());
            assertThat(get(http, mapper, inbox, admin).get(0).path("gate_id").asText()).isEqualTo(gateId.toString());
            assertThat(get(http, mapper, inbox, unauthorized).isEmpty()).isTrue();
            var permitted = get(http, mapper, permissions, admin);
            assertThat(permitted.path("phase").asText()).isEqualTo("awaiting_input");
            assertThat(permitted.path("gate_version").asLong()).isEqualTo(gateVersion);
            assertThat(permitted.at("/permissions/can_submit").asBoolean()).isTrue();
            assertThat(get(http, mapper, permissions, unauthorized).at("/permissions/can_submit").asBoolean()).isFalse();
            var rejected = http.postForEntity(endpoint, new HttpEntity<>(body, unauthorized), String.class);
            assertThat(rejected.getStatusCode()).as("Unauthorized response %s", rejected.getBody())
                    .isEqualTo(HttpStatus.FORBIDDEN);

            var inputs = context.getBean(OwnedGateInputRepository.class);
            assertThat(inputs.pendingGateId(runId)).isEmpty();
            var accepted = http.postForEntity(endpoint, new HttpEntity<>(body, admin), String.class);
            assertThat(accepted.getStatusCode()).as("Accepted response %s", accepted.getBody()).isEqualTo(HttpStatus.ACCEPTED);
            var receipt = mapper.readTree(accepted.getBody()).path("data");
            UUID commandId = UUID.fromString(receipt.path("command_id").asText());
            assertThat(receipt.path("transition").asText()).isEqualTo("on_submit");
            assertThat(receipt.path("resource_version").asLong()).isEqualTo(gateVersion + 1);
            var replay = http.postForEntity(endpoint, new HttpEntity<>(body, admin), String.class);
            assertThat(replay.getStatusCode()).as("Replay response %s", replay.getBody()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(mapper.readTree(replay.getBody()).path("data")).isEqualTo(receipt);
            var status = http.exchange(base + "/api/gates/" + gateId + "/commands/" + commandId,
                    HttpMethod.GET, new HttpEntity<>(admin), String.class);
            assertThat(status.getStatusCode()).as("Command status response %s", status.getBody()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(status.getBody()).at("/data/status").asText()).isEqualTo("accepted");

            assertThat(inputs.pendingGateId(runId)).contains(gateId);
            assertThat(inputs.findFiles(runId, gateId, commandId)).hasSize(1);
            assertThat(context.getBean(ExecutionRunRepository.class).findById(runId).orElseThrow().getStatus())
                    .isEqualTo(RunStatus.QUEUED);
            var stored = context.getBean(ExecutionGateInstanceRepository.class).findById(gateId).orElseThrow();
            assertThat(mapper.readTree(stored.getPayloadJson()).path("worker_commands")).hasSize(1);
            var updated = get(http, mapper, gates, admin).get(0);
            assertThat(updated.path("latest_command_id").asText()).isEqualTo(commandId.toString());
            assertThat(updated.path("payload").has("worker_commands")).isFalse();
            assertThat(get(http, mapper, inbox, admin).isEmpty()).isTrue();
        }
    }

    @Test
    void reviewCycleAndDiscussionCompleteWithoutAnOnlineWorker() throws Exception {
        try (var context = startApi()) {
            UUID runId = UUID.randomUUID();
            UUID gateId = UUID.randomUUID();
            String sha = "a".repeat(40);
            long gateVersion = createGate(context, runId, gateId, "review", NodeKind.HUMAN_APPROVAL,
                    GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION, "DEV", """
                            {"nodes":[{"id":"review","node_kind":"human_approval","assignee":"DEV",
                              "reviewers":["QA"],"on_approve":{"transition":"done"}},
                              {"id":"done","node_kind":"terminal"}]}
                            """, APPROVAL_MARKER, """
                            {"human_approval_contract":"role_review_v1","reviewers":["QA"],
                             "review_base_head_shas":{"main":"%1$s"},"review_tree_shas":{"main":"%1$s"}}
                            """.formatted(sha));
            String base = "http://127.0.0.1:" + context.getWebServer().getPort();
            String reviewUrl = base + "/api/runtime/gates/" + gateId;
            var http = new TestRestTemplate();
            var mapper = context.getBean(ObjectMapper.class);
            String startKey = UUID.randomUUID().toString();
            var admin = login(http, mapper, base, "gate_test_admin", startKey);
            var qa = login(http, mapper, base, "gate_test_qa", startKey);
            var review = get(http, mapper, reviewUrl + "/review", admin);
            assertThat(review.at("/gate/id").asText()).isEqualTo(gateId.toString());
            assertThat(review.at("/permissions/can_start_review").asBoolean()).isTrue();
            String start = """
                    {"expected_gate_version":%d,"initial_verdict":"APPROVE","client_request_id":"%s"}
                    """.formatted(gateVersion, startKey);
            var forbidden = http.postForEntity(reviewUrl + "/start-review", new HttpEntity<>(start, qa), String.class);
            assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            var started = post(http, mapper, reviewUrl + "/start-review", admin, startKey, start, HttpStatus.OK);
            assertThat(started.path("phase").asText()).isEqualTo("REVIEW_IN_PROGRESS");
            assertThat(post(http, mapper, reviewUrl + "/start-review", admin, startKey, start, HttpStatus.OK))
                    .isEqualTo(started);

            String commentKey = UUID.randomUUID().toString();
            String commentBody = "{\"body\":\"Fixture comment\",\"client_request_id\":\"%s\"}".formatted(commentKey);
            var comment = post(http, mapper, reviewUrl + "/review-comments", admin, commentKey, commentBody, HttpStatus.OK);
            assertThat(post(http, mapper, reviewUrl + "/review-comments", admin, commentKey, commentBody, HttpStatus.OK))
                    .isEqualTo(comment);
            String replyKey = UUID.randomUUID().toString();
            post(http, mapper, reviewUrl + "/review-comments/" + comment.path("id").asText() + "/replies", qa,
                    replyKey, "{\"body\":\"Fixture reply\",\"client_request_id\":\"%s\"}".formatted(replyKey), HttpStatus.OK);
            qa.set("X-Include-Discussion-Version", "true");
            var discussion = get(http, mapper, reviewUrl + "/review-comments", qa);
            assertThat(discussion.path("discussion_version").asText()).isNotBlank();
            assertThat(discussion.path("confirmed_context_required").asBoolean()).isTrue();
            assertThat(discussion.at("/comments/0/replies/0/body").asText()).isEqualTo("Fixture reply");

            String voteKey = UUID.randomUUID().toString();
            String vote = """
                    {"expected_cycle_version":%d,"reviewer_role":"QA","verdict":"APPROVE","client_request_id":"%s"}
                    """.formatted(started.at("/cycle/version").asLong(), voteKey);
            var accepted = post(http, mapper, reviewUrl + "/review-decision", qa, voteKey, vote, HttpStatus.ACCEPTED);
            assertThat(accepted.path("command_id").asText()).isNotBlank();
            assertThat(post(http, mapper, reviewUrl + "/review-decision", qa, voteKey, vote, HttpStatus.ACCEPTED))
                    .isEqualTo(accepted);
            assertThat(context.getBean(OwnedGateInputRepository.class).pendingGateId(runId)).contains(gateId);
        }
    }

    private ServletWebServerApplicationContext startApi() {
        String name = "gate_command_" + ++databases;
        new JdbcTemplate(new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword()))
                .execute("CREATE DATABASE " + name);
        var application = SpringApplication.from(ApiApplication::main).run(
                "--server.address=127.0.0.1",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "--server.port=0",
                "--spring.datasource.url=" + database.getJdbcUrl().replace("/" + database.getDatabaseName(), "/" + name),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=default", "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=gate_test_admin",
                "--auth.seed-users[0].display-name=Gate fixture admin",
                "--auth.seed-users[0].password=gate-test-password",
                "--auth.seed-users[0].global-role=ADMIN",
                "--auth.seed-users[1].username=gate_test_qa",
                "--auth.seed-users[1].display-name=Gate fixture QA",
                "--auth.seed-users[1].password=gate-test-password",
                "--auth.seed-users[1].team-role=QA");
        return (ServletWebServerApplicationContext) application.getApplicationContext();
    }

    private static JsonNode post(TestRestTemplate http, ObjectMapper mapper, String url, HttpHeaders headers,
            String key, String body, HttpStatus expected) throws Exception {
        headers.set("Idempotency-Key", key);
        var response = http.postForEntity(url, new HttpEntity<>(body, headers), String.class);
        assertThat(response.getStatusCode()).as("Gate write %s response %s", url, response.getBody()).isEqualTo(expected);
        return mapper.readTree(response.getBody()).path("data");
    }

    private static JsonNode get(TestRestTemplate http, ObjectMapper mapper, String url, HttpHeaders headers)
            throws Exception {
        var response = http.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode()).as("Gate read %s response %s", url, response.getBody()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody()).path("data");
    }

    private static UUID addChat(ServletWebServerApplicationContext context, UUID gateId) {
        UUID owner = context.getBean(UserRepository.class).findByUsername("gate_test_admin").orElseThrow().getId();
        var workers = context.getBean(WorkerRegistryRepository.class);
        var registration = workers.findByWorkerId("gate-test-worker").orElseThrow().registration();
        var identity = registration.identity();
        assertThat(workers.recordSettingsApplied(identity, 0, registration.capacity())).isTrue();
        assertThat(workers.markReady(identity, 0)).isTrue();
        var gate = context.getBean(ExecutionGateInstanceRepository.class).findById(gateId).orElseThrow();
        var run = context.getBean(ExecutionRunRepository.class).findById(gate.getRunId()).orElseThrow();
        var chats = context.getBean(GateChatStore.class);
        UUID conversationId = chats.resolveOwnedConversation(identity, run, gate, owner, () -> {});
        assertThat(chats.findBoundConversationId(gateId, run.getId(), identity.workerId(), owner)).contains(conversationId);
        var other = context.getBean(UserRepository.class).findByUsername("gate_test_qa").orElseThrow().getId();
        assertThat(chats.findBoundConversationId(gateId, run.getId(), identity.workerId(), other)).isEmpty();

        // The API reads history and admits input while the replacement owner is still offline.
        var replacement = new WorkerRegistryRepository.Registration(
                new WorkerRegistryRepository.Identity(identity.workerId(), UUID.randomUUID()), registration.endpoint(),
                registration.workspaceRoot(), registration.executionProfileKey(), registration.capacity(),
                registration.workspaceBindingId());
        assertThat(workers.replaceStarting(replacement, identity.incarnationId())).isTrue();
        assertThat(workers.findByWorkerId(identity.workerId()).orElseThrow().state())
                .isEqualTo(WorkerRegistryRepository.State.STARTING);
        return conversationId;
    }

    private static HttpHeaders login(TestRestTemplate http, ObjectMapper mapper, String base, String username, String key)
            throws Exception {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var response = http.postForEntity(base + "/api/auth/login", new HttpEntity<>(
                "{\"username\":\"%s\",\"password\":\"gate-test-password\"}".formatted(username), headers), String.class);
        assertThat(response.getStatusCode()).as("Fixture login for %s", username).isEqualTo(HttpStatus.OK);
        headers.setBearerAuth(mapper.readTree(response.getBody()).at("/data/token").asText());
        headers.set("Idempotency-Key", key);
        return headers;
    }

    private static long createInputGate(ServletWebServerApplicationContext context, UUID runId, UUID gateId) {
        return createGate(context, runId, gateId, "answer", NodeKind.HUMAN_INPUT, GateKind.HUMAN_INPUT,
                GateStatus.AWAITING_INPUT, null, """
                        {"nodes":[{"id":"answer","title":"Gate fixture chat","type":"human_input","allowed_roles":["DEVELOPER"]}]}
                        """, null, """
                        {"human_input_artifacts":[{"artifact_key":"answer","path":"answer.txt","scope":"run",
                          "workspace_path":".hgsdlc/nodes/answer/attempt-1/answer.txt","expected_previous_sha":null}]}
                        """);
    }

    private static long createGate(ServletWebServerApplicationContext context, UUID runId, UUID gateId,
            String nodeId, String nodeKind, GateKind kind, GateStatus gateStatus, String assignee,
            String flow, String launchParams, String payload) {
        Instant now = Instant.now();
        UUID projectId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        String workerId = "gate-test-worker";
        var provider = context.getBean(ScmProviderConfigRepository.class).saveAndFlush(ScmProviderConfig.builder()
                .id(UUID.randomUUID()).name("Gate fixture SCM").scmProvider("github").createdAt(now).updatedAt(now).build());
        context.getBean(ProjectRepository.class).save(Project.builder().id(projectId).name("Gate fixture")
                .teamId(Project.DEFAULT_TEAM_ID).scmProviderId(provider.getId()).status(ProjectStatus.ACTIVE)
                .createdAt(now).updatedAt(now).build());
        var registration = new WorkerRegistryRepository.Registration(
                new WorkerRegistryRepository.Identity(workerId, UUID.randomUUID()), URI.create("http://127.0.0.1:1"),
                "/tmp/gate-test-worker", "default", 1);
        assertThat(context.getBean(WorkerRegistryRepository.class).insertStarting(registration)).isTrue();
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        var gates = context.getBean(ExecutionGateInstanceRepository.class);
        return transactions.execute(status -> {
            context.getBean(OwnedRunCreationRepository.class).insertRun(RunEntity.builder().id(runId).projectId(projectId)
                    .status(RunStatus.WAITING_GATE).flowCanonicalName("gate@1.0").targetBranch("main")
                    .flowSnapshotJson(flow).launchParamsJson(launchParams)
                    .currentNodeId(nodeId).featureRequest("Gate fixture").createdBy("gate_test_admin")
                    .createdAt(now).build(), workerId);
            context.getBean(ExecutionNodeExecutionRepository.class).save(NodeExecutionEntity.builder()
                    .id(attemptId).runId(runId).nodeId(nodeId).nodeKind(nodeKind).attemptNo(1)
                    .status(NodeExecutionStatus.WAITING_GATE).currentLine(true).startedAt(now).build());
            return gates.save(GateInstanceEntity.builder().id(gateId).runId(runId).nodeExecutionId(attemptId)
                    .nodeId(nodeId).gateKind(kind).status(gateStatus).assigneeRole(assignee).openedAt(now)
                    .payloadJson(payload).build()).getResourceVersion();
        });
    }
}

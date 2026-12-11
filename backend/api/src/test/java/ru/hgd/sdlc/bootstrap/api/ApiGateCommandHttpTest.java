package ru.hgd.sdlc.bootstrap.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateConversationLink;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ApiGateCommandHttpTest {
    @Test
    void submitInputChecksAccessAndReplaysOnePersistedCommand() throws Exception {
        var application = SpringApplication.from(ApiApplication::main).run(
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:gate_http;MODE=PostgreSQL",
                "--spring.datasource.username=sa", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.config.import=classpath:scm-defaults.properties",
                "--hgsdlc.worker.execution-profile-key=default",
                "--app.version=99.1.0",
                "--auth.initialization.mode=seed",
                "--auth.seed-users[0].username=gate_test_admin",
                "--auth.seed-users[0].display-name=Gate fixture admin",
                "--auth.seed-users[0].password=gate-test-password",
                "--auth.seed-users[0].global-role=ADMIN",
                "--auth.seed-users[1].username=gate_test_qa",
                "--auth.seed-users[1].display-name=Gate fixture QA",
                "--auth.seed-users[1].password=gate-test-password",
                "--auth.seed-users[1].team-role=QA");
        try (var context = (ServletWebServerApplicationContext) application.getApplicationContext()) {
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

    private static JsonNode get(TestRestTemplate http, ObjectMapper mapper, String url, HttpHeaders headers)
            throws Exception {
        var response = http.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        assertThat(response.getStatusCode()).as("Gate read %s response %s", url, response.getBody()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(response.getBody()).path("data");
    }

    private static UUID addChat(ServletWebServerApplicationContext context, UUID gateId) {
        UUID conversationId = UUID.randomUUID();
        UUID owner = context.getBean(UserRepository.class).findByUsername("gate_test_admin").orElseThrow().getId();
        var factory = context.getBean(EntityManagerFactory.class);
        try (var entityManager = factory.createEntityManager()) {
            var transaction = entityManager.getTransaction();
            transaction.begin();
            Instant now = Instant.now();
            entityManager.persist(AssistantConversationEntity.builder().id(conversationId).ownerUserId(owner)
                    .title("Gate fixture chat").conversationKind(ConversationKind.GATE).createdAt(now).updatedAt(now).build());
            entityManager.persist(GateConversationLink.builder().gateId(gateId).conversationId(conversationId)
                    .createdAt(now).build());
            transaction.commit();
        }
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
                    .flowSnapshotJson("""
                            {"nodes":[{"id":"answer","type":"human_input","allowed_roles":["DEVELOPER"]}]}
                            """)
                    .currentNodeId("answer").featureRequest("Supply test input").createdBy("gate_test_admin")
                    .createdAt(now).build(), workerId);
            context.getBean(ExecutionNodeExecutionRepository.class).save(NodeExecutionEntity.builder()
                    .id(attemptId).runId(runId).nodeId("answer").nodeKind(NodeKind.HUMAN_INPUT).attemptNo(1)
                    .status(NodeExecutionStatus.WAITING_GATE).currentLine(true).startedAt(now).build());
            return gates.save(GateInstanceEntity.builder().id(gateId).runId(runId).nodeExecutionId(attemptId)
                    .nodeId("answer").gateKind(GateKind.HUMAN_INPUT).status(GateStatus.AWAITING_INPUT).openedAt(now)
                    .payloadJson("""
                            {"human_input_artifacts":[{"artifact_key":"answer","path":"answer.txt","scope":"run",
                              "workspace_path":".hgsdlc/nodes/answer/attempt-1/answer.txt","expected_previous_sha":null}]}
                            """).build()).getResourceVersion();
        });
    }
}

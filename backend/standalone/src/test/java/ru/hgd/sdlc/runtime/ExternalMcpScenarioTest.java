package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1",
        classes = {HgdSdlcApplication.class, ExternalRuntimeControllerTest.AgentStubs.class})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "HG_MCP_TEST", matches = "true")
class ExternalMcpScenarioTest extends RuntimeIntegrationTestBase {
    @Value("${hgsdlc.worker.workspace-root}")
    private Path workerWorkspace;

    @Autowired
    private CodingAgentModelCatalogPort modelCatalog;

    @Autowired private ApiKeyCommandUseCase keys;

    @LocalServerPort private int port;
    @Autowired private ExecutionNodeExecutionRepository executions;
    @Autowired private GateReviewCycleRepository cycles;
    @Autowired private GateReviewSlotRepository slots;
    @Autowired private UserManagementCommandUseCase users;
    @Autowired private JdbcTemplate db;

    @Test
    void reviewFlowDrivesTheInstalledClient() throws Exception {
        Path python = Path.of(System.getenv("HG_MCP_PYTHON"));
        assertTrue(python.isAbsolute() && Files.isExecutable(python), "HG_MCP_PYTHON must be an absolute interpreter");
        Path root = Path.of("..").toAbsolutePath().normalize();
        Path tests = root.resolve("tools/hg-mcp/tests");
        Path scenario = tests.resolve("test_e2e.py");
        checkRunnable(python, scenario);
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repo = remoteRepo.toUri().toString();
        configureRuntime(workerWorkspace, repo);
        awaitWorkerSettingsApplied("worker_solo");
        await().atMost(Duration.ofSeconds(10)).ignoreException(RunModelException.class).untilAsserted(() ->
                assertThat(modelCatalog.loadModels("codex")).extracting(AcpModelInfo::modelId).contains("test-model"));

        UUID teamId = createTeam("mcp-" + UUID.randomUUID()).getId();
        UUID a = createProject(repo, teamId).getId();
        UUID b = createProject(repo, teamId).getId();
        UUID c = createProject(repo, teamId).getId();
        var user = createTeamUser("mcp-dev", "fixture", TeamRole.DEV, teamId);
        var owner = createTeamUser("mcp-owner", "fixture", TeamRole.PRODUCT_OWNER, teamId);
        var qa = createTeamUser("mcp-qa", "fixture", TeamRole.QA, teamId);
        var sa = createTeamUser("mcp-sa", "fixture", TeamRole.SA, teamId);
        var allowed = Set.of(a.toString(), b.toString());
        var k = issue("K", asUser(user), allowed);
        var l = issue("L", asUser(user), Set.of(c.toString()));
        var system = issue("S", ApiKeyActor.system(), allowed);
        var yaml = Files.readString(tests.resolve("fixtures/review-flow.yaml"));
        var flow = publish("hg-review", yaml, "prepare");
        var probe = publish("hg-review-probe", terminalFlowFixtureYaml("hg-review-probe")
                .replace("start_node_id: complete", "start_node_id: complete\nfailure_node_id: complete"), "complete");
        var child = new ProcessBuilder(python.toString(), "-I", scenario.toString()).directory(tempDir.toFile());
        var env = child.environment();
        env.clear();
        env.put("HOME", tempDir.toString());
        env.put("PATH", python.getParent() + ":/usr/bin:/bin");
        env.put("HG_MCP_TEST", "true");
        env.put("HG_BASE_URL", "http://127.0.0.1:" + port);
        env.put("HG_TEST_BIN", python.resolveSibling("hg-mcp").toString());
        env.put("HG_TEST_PROJECT_A", a.toString());
        env.put("HG_TEST_PROJECT_B", b.toString());
        env.put("HG_TEST_PROJECT_C", c.toString());
        env.put("HG_TEST_FLOW", flow);
        env.put("HG_TEST_PROBE_FLOW", probe);
        env.put("HG_TEST_ANSWERS", objectMapper.writeValueAsString(List.of(
                Map.of("duplicate_request", "Return existing request"), Map.of("notification", "Owner only"))));
        env.put("HG_API_KEY", k.plaintext());
        env.put("HG_TEST_L_KEY", l.plaintext());
        env.put("HG_TEST_S_KEY", system.plaintext());
        env.put("HG_TEST_V_KEY", issue("V", asUser(owner), allowed).plaintext());
        env.put("HG_TEST_QA_KEY", issue("QA", asUser(qa), allowed).plaintext());
        env.put("HG_TEST_SA_KEY", issue("SA", asUser(sa), allowed).plaintext());
        drive(child, message -> {
            switch (message.path("op").asText()) {
                case "verify" -> verifyHistory(UUID.fromString(message.path("run_id").asText()),
                        UUID.fromString(message.path("ci_run_id").asText()), a, b, k.key().getId(), system.key().getId(),
                        user, owner, qa, sa);
                case "revoke" -> keys.revokeApiKey(k.key().getId());
                case "delete_user" -> users.deleteUser(new DeleteUserCommand(user.getId(), "admin"));
                case "done" -> {}
                default -> throw new AssertionError("Unexpected test driver operation");
            }
        });
    }

    private void checkRunnable(Path python, Path test) {
        assertTrue(Files.isRegularFile(test), "Missing acceptance runner");
        assertTrue(Files.isExecutable(python.resolveSibling("hg-mcp")), "Install the local hg-mcp wheel first");
    }

    private String publish(String id, String yaml, String first) {
        var model = new FlowYamlParser(new JsonSchemaValidator(objectMapper)).parse(yaml);
        var validator = new FlowValidator(CatalogTextLength.CODE_POINTS);
        assertThat(validator.validate(model)).isEmpty();
        assertThat(validator.validateForPublish(model)).isEmpty();
        return createPublishedFlow(id, yaml, first).getCanonicalName();
    }

    private ApiKeyActor asUser(User actor) {
        return new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId());
    }

    private ApiKeyCommandUseCase.CreateApiKeyResult issue(String name, ApiKeyActor actor, Set<String> projects) {
        return keys.createApiKey(name, Instant.now().plusSeconds(1200), projects, "admin", actor);
    }

    /** The child sends only bounded, secret-free control messages. Python captures all actual MCP traffic. */
    @FunctionalInterface
    private interface DriverEvent {
        void accept(JsonNode message) throws Exception;
    }

    private void drive(ProcessBuilder builder, DriverEvent handle) throws Exception {
        var driver = builder.start();
        var last = new AtomicReference<>("step start 0");
        var readers = Executors.newFixedThreadPool(2);
        try {
            var progress = readers.submit(() -> {
                try (var stderr = driver.errorReader(StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = stderr.readLine()) != null) {
                        if (line.matches("step [a-z0-9_]{1,48} [A-Z_0-9]{1,45}")) last.set(line);
                    }
                }
                return true;
            });
            var channel = readers.submit(() -> {
                try (var input = driver.inputReader(StandardCharsets.UTF_8);
                     var output = driver.outputWriter(StandardCharsets.UTF_8)) {
                    String line;
                    var expected = new ArrayDeque<>(List.of("verify", "revoke", "delete_user", "done"));
                    while ((line = input.readLine()) != null) {
                        if (line.length() > 1024 || expected.isEmpty()) throw new AssertionError("Unexpected driver output");
                        JsonNode request;
                        try {
                            request = objectMapper.readTree(line);
                            assertTrue(expected.remove().equals(request.path("op").asText()), "Wrong driver phase");
                        } catch (IOException malformed) {
                            throw new AssertionError("Invalid scenario control message");
                        }
                        handle.accept(request);
                        output.write("{\"ok\":true}\n");
                        output.flush();
                    }
                    return expected.isEmpty();
                }
            });
            try {
                boolean complete = channel.get(15, TimeUnit.MINUTES);
                assertTrue(driver.waitFor(10, TimeUnit.SECONDS), "Driver failed to exit");
                progress.get(5, TimeUnit.SECONDS);
                assertTrue(complete && driver.exitValue() == 0, "Scenario incomplete, " + last.get());
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof AssertionError assertion) throw assertion;
                throw new AssertionError("Control channel failed, " + last.get());
            } catch (TimeoutException timeout) {
                throw new AssertionError("Scenario timed out, " + last.get());
            }
        } finally {
            driver.descendants().forEach(ProcessHandle::destroyForcibly);
            driver.destroyForcibly();
            readers.shutdownNow();
        }
    }

    private void verifyHistory(UUID runId, UUID ciRunId, UUID project, UUID ciProject, UUID k, UUID s,
                               User author, User owner, User qa, User sa) throws Exception {
        var run = waitForRunStatus(runId, Duration.ofSeconds(30), RunStatus.COMPLETED, RunStatus.FAILED);
        assertThat(run.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.getProjectId()).isEqualTo(project);
        assertThat(run.getCreatedBy()).isEqualTo(author.getUsername());
        assertThat(runRepository.findByProjectIdOrderByCreatedAtDesc(project)).hasSize(1);
        assertThat(runRepository.findByProjectIdOrderByCreatedAtDesc(ciProject)).hasSize(4)
                .filteredOn(r -> r.getStatus() == RunStatus.CANCELLED).hasSize(1);
        verifyCreation(runId, k, author.getId(), "HUMAN");
        verifyCreation(ciRunId, s, s, "SYSTEM");
        var ci = waitForRunStatus(ciRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        assertThat(ci.getProjectId()).isEqualTo(ciProject);
        assertThat(ci.getCreatedBy()).isEqualTo("system");
        var assigned = waitForGateStatus(ciRunId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        assertThat(assigned.getNodeId()).isEqualTo("simple");
        assertThat(assigned.getAssigneeRole()).isEqualTo("PRODUCT_OWNER");

        var history = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
        assertThat(history).hasSize(6).allMatch(gate -> gate.getClosedAt() != null);
        assertThat(history.stream().filter(g -> g.getNodeId().equals("input")))
                .singleElement().satisfies(g -> assertThat(g.getStatus()).isEqualTo(GateStatus.SUBMITTED));
        var questions = history.stream().filter(g -> g.getNodeId().equals("clarify")).toList();
        assertThat(questions).hasSize(2).allMatch(g -> g.getStatus() == GateStatus.SUBMITTED);
        assertThat(questions).extracting(g -> g.getNodeExecutionId()).containsOnly(questions.getFirst().getNodeExecutionId());
        var approvals = history.stream().filter(g -> g.getNodeId().equals("simple")).toList();
        assertThat(approvals).extracting(g -> g.getStatus()).containsExactly(GateStatus.APPROVED, GateStatus.REWORK_REQUESTED);
        assertThat(approvals).extracting(g -> g.getId()).doesNotHaveDuplicates();
        for (var gate : approvals) {
            assertThat(objectMapper.readTree(gate.getPayloadJson()).path("decision_actor_id").asText())
                    .isEqualTo(owner.getUsername());
        }
        var reviewerGate = history.stream().filter(g -> g.getNodeId().equals("review")).findFirst().orElseThrow();
        assertThat(reviewerGate.getStatus()).isEqualTo(GateStatus.APPROVED);
        var cycle = cycles.findByGateId(reviewerGate.getId()).orElseThrow();
        assertThat(cycle.getInitiatedByUserId()).isEqualTo(owner.getId());
        assertThat(slots.findByCycleId(cycle.getId())).hasSize(2).allSatisfy(slot -> {
            assertThat(slot.getReviewerUserId()).isEqualTo(slot.getReviewerRole() == TeamRole.QA ? qa.getId() : sa.getId());
        });
        var drafts = executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "draft");
        assertThat(drafts).extracting(entry -> entry.getAttemptNo()).containsExactly(2, 1);
        for (String id : List.of("prepare", "input", "clarify", "change", "review", "done")) {
            assertThat(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, id)).as(id).hasSize(1);
        }
    }

    private void verifyCreation(UUID id, UUID credential, UUID actor, String type) {
        var event = db.queryForMap(
                "SELECT actor_id, actor_type FROM audit_events WHERE run_id = ? AND event_type = 'run_created'", id);
        assertThat(event.get("actor_type").toString()).isEqualTo(type);
        assertThat(event.get("actor_id").toString()).isEqualTo(actor.toString());
        assertThat(db.queryForObject("SELECT api_key_id FROM runs WHERE id = ?", UUID.class, id))
                .isEqualTo(credential);
    }
}

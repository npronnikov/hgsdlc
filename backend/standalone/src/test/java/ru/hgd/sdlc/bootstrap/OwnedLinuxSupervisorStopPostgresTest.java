package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledOnOs(OS.LINUX)
@EnabledIfSystemProperty(named = "hgsdlc.process-supervisor.path", matches = ".+")
@EnabledIfSystemProperty(named = "hgsdlc.test.native-postgres.url", matches = ".+")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=standalone", "hgsdlc.worker.id=linux-supervisor-test",
        "hgsdlc.worker.execution-profile-key=local", "hgsdlc.worker.endpoint=http://127.0.0.1:8080"
})
class OwnedLinuxSupervisorStopPostgresTest extends RuntimeIntegrationTestBase {
    private static final UUID VOLUME_ID = UUID.randomUUID();
    private static final Duration WAIT = Duration.ofSeconds(15);

    @TempDir
    static Path volume;

    @TempDir
    static Path controlRoot;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), VOLUME_ID.toString());
        String url = System.getProperty("hgsdlc.test.native-postgres.url");
        String username = System.getProperty("hgsdlc.test.native-postgres.username");
        String databasePassword = System.getProperty("hgsdlc.test.native-postgres.password",
                System.getenv("HGSDLC_TEST_NATIVE_POSTGRES_PASSWORD"));
        var dataSource = new DriverManagerDataSource(url, username, databasePassword);
        WorkerSchemaTestDatabase.migrate(dataSource);
        WorkerSchemaTestDatabase.setQueuePollInterval(dataSource, Duration.ofMillis(250));
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> databasePassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
        registry.add("hgsdlc.worker.workspace-volume-id", VOLUME_ID::toString);
        registry.add("hgsdlc.process-supervisor.control-root", controlRoot::toString);
    }

    @Autowired
    WorkerRegistryRepository registry;

    @Autowired
    WorkerProcessConfiguration.WorkerProcessResources resources;

    @Autowired
    AcpProcessLauncher acp;

    @Autowired
    RunGitCommandRunner git;

    @Test
    void publicStopReapsTheDetachedTreeAndWaitsForAnAdmittedJavaWriter() throws Exception {
        var identity = resources.processes().identity();
        var launchDirectory = resources.lease().launchDirectory();
        var tickets = new LaunchTicketStore(launchDirectory, VOLUME_ID, identity.workerId(), objectMapper);
        Path probe = Files.createDirectory(volume.resolve("native-stop-probe"));
        var remote = initGitRemoteRepoOnce().toUri().toString();
        prepareWorker(remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("linux-supervisor-stop", runningCommandFlow("linux-supervisor-stop", launchDirectory, probe), "command");
        String token = loginFresh("admin", "admin");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Exercise Linux Stop",
                "isolated_attempt_sessions", null);
        var writerStarted = new CountDownLatch(1);
        var writerInterrupted = new CountDownLatch(1);
        var releaseWriter = new CountDownLatch(1);

        UUID launchId;
        try (var executor = Executors.newSingleThreadExecutor()) {
            // Let the owned dispatcher admit and start the native command before holding the extra writer permit.
            Path writerOutput = probe.resolve("writer");
            await().atMost(WAIT).until(() -> Files.exists(writerOutput) && Files.size(writerOutput) > 0);
            var writer = executor.submit(() -> {
                try (var permit = resources.processes().activities().enterWriter(runId)) {
                    writerStarted.countDown();
                    while (true) {
                        try {
                            releaseWriter.await();
                            return;
                        } catch (InterruptedException stopped) {
                            writerInterrupted.countDown();
                        }
                    }
                }
            });
            try {
                assertThat(writerStarted.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                launchId = UUID.fromString(Files.readString(probe.resolve("launch.id")).trim());
                long root = readPid(probe.resolve("root.pid"));
                long child = readPid(probe.resolve("child.pid"));
                assertThat(tickets.readAll()).anySatisfy(ticket -> {
                    assertThat(ticket.launchId()).isEqualTo(launchId);
                    assertThat(ticket.runId()).isEqualTo(runId);
                    assertThat(ticket.incarnationId()).isEqualTo(identity.incarnationId());
                });
                Path metadata = launchDirectory.resolve(launchId + ".supervisor");
                var recorded = objectMapper.readTree(Files.readString(metadata));
                long helper = recorded.path("helperPid").asLong();
                assertThat(recorded.path("protocolVersion").asInt()).isEqualTo(1);
                assertThat(recorded.path("phase").asText()).isEqualTo("START_INTENT");
                assertThat(helper).isPositive();
                assertThat(ProcessHandle.of(root).orElseThrow().parent().orElseThrow().pid()).isEqualTo(helper);
                assertThat(sessionId(child)).isEqualTo(child);

                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                        .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
                assertThat(writerInterrupted.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                await().atMost(WAIT).until(() -> processReaped(root) && processReaped(child) && processReaped(helper));
                assertThat(runRepository.findStatusById(runId)).contains(RunStatus.STOPPING);
            } finally {
                releaseWriter.countDown();
            }
            writer.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            if (runRepository.findStatusById(runId).filter(RunStatus.RUNNING::equals).isPresent()) {
                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token));
            }
        }
        waitForRunStatus(runId, WAIT, RunStatus.CANCELLED);
        assertThat(tickets.readAll()).noneMatch(ticket -> ticket.runId().equals(runId));
        assertThat(launchDirectory.resolve(launchId + ".supervisor")).doesNotExist();
    }

    @Test
    void acpInitializesAndStopsThroughTheLinuxSupervisor() throws Exception {
        UUID contextId = UUID.randomUUID();
        Path workspace = Files.createDirectory(volume.resolve(contextId.toString()));
        Path peer = Files.createDirectory(workspace.resolve("peer"));
        settingsService.updateRuntimeAgentLaunchCommand("qwen", AcpShellFixture.command(peer, "normal"), "test");
        var identity = resources.processes().identity();
        var tickets = new LaunchTicketStore(resources.lease().launchDirectory(), VOLUME_ID,
                identity.workerId(), objectMapper);
        var started = acp.start("qwen", workspace, contextId, List.of(), Map.of(), Duration.ofSeconds(5));
        long payload;
        try {
            var session = started.connection().newSession(workspace, Duration.ofSeconds(5));
            assertThat(session.sessionId()).isEqualTo("fixture-session");
            payload = readPid(peer.resolve("pid.txt"));
            assertThat(payload).isNotEqualTo(started.process().pid());
            assertThat(tickets.readAll()).anySatisfy(ticket -> {
                assertThat(ticket.runId()).isEqualTo(contextId);
                assertThat(resources.lease().launchDirectory().resolve(ticket.launchId() + ".supervisor")).isRegularFile();
            });
        } finally {
            acp.stop(started);
        }
        assertThat(processReaped(payload)).isTrue();
        assertThat(tickets.readAll()).noneMatch(ticket -> ticket.runId().equals(contextId));
    }

    @Test
    void publicStopReapsSameRunAcpShellAndGitAndLeavesNeighborWriting() throws Exception {
        var remote = initGitRemoteRepoOnce().toUri().toString();
        prepareWorker(remote);
        var identity = resources.processes().identity();
        Path launchDirectory = resources.lease().launchDirectory();
        var tickets = new LaunchTicketStore(launchDirectory, VOLUME_ID, identity.workerId(), objectMapper);
        Path probeA = Files.createDirectory(volume.resolve("mixed-stop-a"));
        Path probeB = Files.createDirectory(volume.resolve("mixed-stop-b"));
        var flowA = createPublishedFlow("linux-mixed-stop-a", runningCommandFlow("linux-mixed-stop-a", launchDirectory, probeA),
                "command");
        var flowB = createPublishedFlow("linux-mixed-stop-b", runningCommandFlow("linux-mixed-stop-b", launchDirectory, probeB),
                "command");
        String token = loginFresh("admin", "admin");
        UUID runA = createRunViaApi(token, createProject(remote).getId(), flowA.getCanonicalName(),
                "Exercise mixed-scope Stop");
        try {
            UUID runB = createRunViaApi(token, createProject(remote).getId(), flowB.getCanonicalName(),
                    "Keep neighboring Run active");
            try {
                awaitWrites(probeA.resolve("writer"));
                awaitWrites(probeB.resolve("writer"));
                Path workspaceA = Path.of(runRepository.findById(runA).orElseThrow().getWorkspaceRoot());
                Path peer = Files.createDirectory(workspaceA.resolve("mixed-stop-peer"));
                settingsService.updateRuntimeAgentLaunchCommand("qwen", AcpShellFixture.command(peer, "normal"), "test");

                try (var executor = Executors.newSingleThreadExecutor()) {
                    try {
                        var agent = acp.start("qwen", workspaceA, runA, List.of(), Map.of(), Duration.ofSeconds(5));
                        assertThat(agent.connection().newSession(workspaceA, Duration.ofSeconds(5)).sessionId())
                                .isEqualTo("fixture-session");
                        Path gitPid = probeA.resolve("git.pid");
                        Path gitWrites = probeA.resolve("git-writes");
                        Path gitStdout = probeA.resolve("git.stdout");
                        Path gitStderr = probeA.resolve("git.stderr");
                        String gitAlias = """
                                alias.s7-write=!echo $$ > "$S7_GIT_PID"; while :; do printf . >> "$S7_GIT_WRITES"; sleep 0.05; done
                                """.strip();
                        var gitTask = executor.submit(() -> git.runGitCommand(runA, List.of("git", "-c", gitAlias,
                                        "s7-write"), workspaceA,
                                Map.of("S7_GIT_PID", gitPid.toString(), "S7_GIT_WRITES", gitWrites.toString()),
                                90, gitStdout, gitStderr));
                        awaitWrites(gitWrites);

                        UUID shellTicket = UUID.fromString(Files.readString(probeA.resolve("launch.id")).trim());
                        UUID neighborTicket = UUID.fromString(Files.readString(probeB.resolve("launch.id")).trim());
                        var activeA = tickets.readAll().stream().filter(ticket -> ticket.runId().equals(runA)).toList();
                        assertThat(activeA).hasSize(3);
                        assertThat(activeA).anyMatch(ticket -> ticket.launchId().equals(shellTicket));
                        assertThat(activeA).anyMatch(ticket -> workspaceA.equals(ticket.workingDirectory())
                                && ticket.stdoutPath() == null && ticket.stderrPath() == null);
                        assertThat(activeA).anyMatch(ticket -> gitStdout.equals(ticket.stdoutPath()));
                        var helpers = activeA.stream().map(ticket -> assertHelperIdentity(launchDirectory, ticket.launchId()))
                                .toList();
                        var payloads = List.of(readPid(probeA.resolve("root.pid")), readPid(probeA.resolve("child.pid")),
                                readPid(peer.resolve("pid.txt")), readPid(gitPid));
                        assertThat(helpers).doesNotHaveDuplicates().doesNotContainAnyElementsOf(payloads);

                        requestStop(token, runA);
                        waitForRunStatus(runA, WAIT, RunStatus.CANCELLED);
                        await().atMost(WAIT).until(() -> helpers.stream().allMatch(OwnedLinuxSupervisorStopPostgresTest::processReaped)
                                && payloads.stream().allMatch(OwnedLinuxSupervisorStopPostgresTest::processReaped));
                        assertThat(tickets.readAll()).noneMatch(ticket -> ticket.runId().equals(runA));
                        try {
                            assertThat(gitTask.get(WAIT.toMillis(), TimeUnit.MILLISECONDS).exitCode()).isNotZero();
                        } catch (ExecutionException stopped) {
                            assertThat(stopped.getCause()).isInstanceOf(IOException.class);
                        }

                        long neighborSize = Files.size(probeB.resolve("writer"));
                        await().atMost(WAIT).until(() -> Files.size(probeB.resolve("writer")) > neighborSize);
                        assertThat(runRepository.findStatusById(runB)).contains(RunStatus.RUNNING);
                        assertThat(tickets.readAll()).anyMatch(ticket -> ticket.runId().equals(runB)
                                && ticket.launchId().equals(neighborTicket));
                    } finally {
                        stopIfRunning(token, runA);
                    }
                }
            } finally {
                stopIfRunning(token, runB);
            }
        } finally {
            stopIfRunning(token, runA);
        }
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void operatorShutdownReapsTheDetachedTreeAndRetiresTheEmbeddedWorker() throws Exception {
        var identity = resources.processes().identity();
        Path launchDirectory = resources.lease().launchDirectory();
        Path probe = Files.createDirectory(volume.resolve("operator-shutdown-probe"));
        var remote = initGitRemoteRepoOnce().toUri().toString();
        prepareWorker(remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("linux-operator-shutdown",
                runningCommandFlow("linux-operator-shutdown", launchDirectory, probe), "command");
        String token = loginFresh("admin", "admin");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Exercise operator shutdown");
        awaitWrites(probe.resolve("writer"));
        long root = readPid(probe.resolve("root.pid"));
        long child = readPid(probe.resolve("child.pid"));
        assertThat(sessionId(child)).isEqualTo(child);

        mockMvc.perform(post("/api/runtime/server-state/workers/shutdown")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("worker_id", identity.workerId(),
                                "incarnation_id", identity.incarnationId()))))
                .andExpect(status().isAccepted());
        waitForRunStatus(runId, WAIT, RunStatus.CANCELLED);
        await().atMost(WAIT).until(() -> registry.findOperatorShutdown(identity).orElseThrow().completed());

        assertThat(runRepository.findById(runId).orElseThrow().getErrorCode()).isEqualTo("WORKER_OPERATOR_SHUTDOWN");
        assertThat(processReaped(root) && processReaped(child)).isTrue();
        assertThat(registry.heartbeat(identity, 1)).isFalse();
    }

    private void prepareWorker(String remote) {
        var identity = resources.processes().identity();
        configureRuntime(volume, remote);
        long desired = jdbcTemplate.queryForObject("""
                SELECT CAST(setting_value AS BIGINT) FROM system_settings
                WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
        await().atMost(WAIT).untilAsserted(() -> {
            var worker = registry.findByWorkerId(identity.workerId()).orElseThrow();
            assertThat(worker.state()).isEqualTo(WorkerRegistryRepository.State.READY);
            assertThat(worker.settingsAppliedRevision()).isEqualTo(desired);
        });
    }

    private void awaitWrites(Path path) {
        await().atMost(WAIT).until(() -> Files.exists(path) && Files.size(path) > 0);
    }

    private void requestStop(String token, UUID runId) throws Exception {
        mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
    }

    private void stopIfRunning(String token, UUID runId) throws Exception {
        if (runRepository.findStatusById(runId).filter(RunStatus.RUNNING::equals).isPresent()) {
            requestStop(token, runId);
            waitForRunStatus(runId, WAIT, RunStatus.CANCELLED);
        }
    }

    private long assertHelperIdentity(Path launchDirectory, UUID launchId) {
        try {
            var metadata = objectMapper.readTree(Files.readString(launchDirectory.resolve(launchId + ".supervisor")));
            assertThat(metadata.path("phase").asText()).isEqualTo("START_INTENT");
            long helper = metadata.path("helperPid").asLong();
            assertThat(helper).isPositive();
            return helper;
        } catch (IOException missing) {
            throw new java.io.UncheckedIOException(missing);
        }
    }

    private static long readPid(Path path) throws IOException {
        return Long.parseLong(Files.readString(path).trim());
    }

    private static boolean processReaped(long pid) {
        return Files.notExists(Path.of("/proc", Long.toString(pid)));
    }

    private static long sessionId(long pid) throws IOException {
        String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
        return Long.parseLong(stat.substring(stat.lastIndexOf(')') + 2).split(" ")[3]);
    }

    private static String runningCommandFlow(String flowId, Path launchDirectory, Path probe) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Linux supervisor Stop
                status: published
                start_node_id: command
                failure_node_id: complete
                nodes:
                  - id: command
                    title: Run until Stop
                    type: command
                    instruction: |
                      set -eu
                      launch_directory='%s'
                      probe='%s'
                      launch_id=$(tr '\\000' '\\n' < "/proc/$PPID/cmdline" | awk 'found { print; exit } $0 == "--ticket" { found = 1 }')
                      test -n "$launch_id"
                      test -s "$launch_directory/$launch_id.json"
                      test -s "$launch_directory/$launch_id.supervisor"
                      printf '%%s\\n' "$launch_id" > "$probe/launch.id"
                      printf '%%s\\n' "$$" > "$probe/root.pid"
                      setsid bash -c 'printf "%%s\\n" "$$" > "$1/child.pid"; while :; do printf . >> "$1/writer"; sleep 0.05; done' child "$probe" &
                      wait
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, launchDirectory, probe);
    }
}

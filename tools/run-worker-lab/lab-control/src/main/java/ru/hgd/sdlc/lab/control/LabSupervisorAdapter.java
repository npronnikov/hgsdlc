package ru.hgd.sdlc.lab.control;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class LabSupervisorAdapter {
    private final GitFixtureFactoryAdapter fixtures;
    private final ObservationReaderAdapter observer;
    private final Path root;
    private final Path workerJar;
    private final String agent;
    private final RuntimeFixtureClient runtime;
    private final List<String> workerIds;
    private final Map<String, Process> children = new LinkedHashMap<>();
    private final String internalToken = UUID.randomUUID().toString();
    private String encryptionKey;
    private FileChannel channel;
    private FileLock lease;

    public LabSupervisorAdapter(GitFixtureFactoryAdapter fixtures, ObservationReaderAdapter observer, RuntimeFixtureClient runtime,
                         @Value("${laboratory.root}") String root,
                         @Value("${laboratory.worker-jar}") String workerJar,
                         @Value("${laboratory.agent}") String agent,
                         @Value("${laboratory.workers}") int workers) {
        this.fixtures = fixtures;
        this.observer = observer;
        this.runtime = runtime;
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.workerJar = Path.of(workerJar).toAbsolutePath().normalize();
        this.agent = agent;
        this.workerIds = switch (workers) {
            case 2 -> List.of("dc1/run-0", "dc1/run-1");
            case 6 -> List.of("dc1/run-0", "dc1/run-1", "dc1/run-2", "dc2/run-0", "dc2/run-1", "dc2/run-2");
            default -> throw new IllegalArgumentException("Expected 2 or 6 workers");
        };
    }

    public synchronized void start() throws IOException, InterruptedException {
        if (!Files.isRegularFile(workerJar)) {
            throw new IOException("Build runtime/cluster before starting the lab");
        }
        for (String variable : List.of("LAB_DB_USER", "LAB_DB_PASSWORD", "LAB_JDBC_URL")) {
            if (System.getenv(variable) == null) throw new IllegalStateException("Missing " + variable);
        }
        Files.createDirectories(root);
        channel = FileChannel.open(root.resolve(".supervisor-lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lease = channel.tryLock();
        if (lease == null) throw new IOException("Another supervisor holds this lab root");
        encryptionKey = loadKey();
        fixtures.prepare(root.resolve("fixtures"));
        launch(workerIds.getFirst());
        URI first = runtime.awaitWorker(() -> {
            String id = workerIds.getFirst();
            if (!children.get(id).isAlive()) throw new IllegalStateException("Worker JVM stopped during startup: " + id);
            return address(id);
        });
        runtime.configure(first, root, agent);
        for (String workerId : workerIds.subList(1, workerIds.size())) launch(workerId);
    }

    public List<String> workerIds() { return workerIds; }

    public synchronized Map<String, Object> state(String worker) {
        requireWorker(worker);
        Process process = children.get(worker);
        boolean alive = process != null && process.isAlive();
        return Map.of("workerId", worker, "alive", alive, "pid", process == null ? 0 : process.pid());
    }

    public synchronized void restart(String worker, boolean crash) throws IOException, InterruptedException {
        requireWorker(worker);
        stop(worker, crash);
        launch(worker);
    }

    public synchronized void start(String worker) throws IOException {
        requireWorker(worker);
        var current = children.get(worker);
        if (current == null || !current.isAlive()) launch(worker);
    }

    public synchronized void stop(String worker, boolean crash) throws IOException, InterruptedException {
        requireWorker(worker);
        Process process = children.get(worker);
        if (process == null || !process.isAlive()) return;
        if (crash) process.destroyForcibly();
        else process.destroy();
        if (!process.waitFor(Duration.ofSeconds(30).toMillis(), TimeUnit.MILLISECONDS)) {
            throw new IOException("Worker still running: " + worker);
        }
    }

    public synchronized URI address(String worker) {
        requireWorker(worker);
        var process = children.get(worker);
        if (process == null || !process.isAlive()) return null;
        URI address = observer.address(worker);
        if (address == null) return null;
        if (!"http".equals(address.getScheme()) || !"127.0.0.1".equals(address.getHost()) || address.getPort() <= 0) {
            throw new IllegalStateException("Unexpected worker address");
        }
        return address;
    }

    public String internalToken() { return internalToken; }

    public String token(URI address) { return runtime.token(address); }

    private void requireWorker(String id) {
        if (!workerIds.contains(id)) throw new IllegalArgumentException("Unknown lab worker");
    }

    private void launch(String id) throws IOException {
        Path volume = root.resolve("workers").resolve(id);
        Files.createDirectories(volume);
        Path temporary = Files.createDirectories(volume.resolve("tmp"));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        String threadNamePrefix = "w" + (workerIds.indexOf(id) + 1) + "-thread";
        var builder = new ProcessBuilder(java.toString(), "-Djava.io.tmpdir=" + temporary, "-DsocksNonProxyHosts=127.0.0.1|localhost", "-Xmx512m", "-XX:ActiveProcessorCount=2",
                "-jar", workerJar.toString(), "--server.port=0", "--server.address=127.0.0.1",
                "--spring.profiles.active=local", "--catalog.seed.repo-url=", "--spring.h2.console.enabled=false",
                "--lab.worker.thread-name-prefix=" + threadNamePrefix,
                "--logging.file.name=" + volume.resolve("app.log"));
        Map<String, String> env = builder.environment();
        env.remove("LAB_OBSERVER_PASSWORD");
        env.put("LAB_WORKER_ID", id);
        env.put("LAB_WORKER_WORKSPACE", volume.resolve("workspace").toString());
        env.put("LAB_WORKER_SECRET", internalToken);
        env.put("LAB_AGENT_HISTORY", volume.resolve("agent-history").toString());
        env.put("DB_URL", env.get("LAB_JDBC_URL") + (env.get("LAB_JDBC_URL").contains("?") ? "&" : "?") + "ApplicationName=" + id);
        env.put("DB_USERNAME", env.get("LAB_DB_USER"));
        env.put("DB_PASSWORD", env.remove("LAB_DB_PASSWORD"));
        env.put("HGSDLC_SECRET_STORE_ENCRYPTION_KEY", encryptionKey);
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_ALLOW_PROTOCOL", "file");
        builder.directory(volume.toFile());
        builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(volume.resolve("worker.log").toFile()));
        children.put(id, builder.start());
    }

    private String loadKey() throws IOException {
        Path path = root.resolve(".runtime-key");
        if (!Files.exists(path)) {
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(path, Base64.getEncoder().encodeToString(key));
        }
        return Files.readString(path).strip();
    }

    @PreDestroy
    public synchronized void close() throws IOException {
        boolean interrupted = false;
        children.values().forEach(Process::destroy);
        for (Process process : children.values()) {
            try {
                if (!process.waitFor(25, TimeUnit.SECONDS)) process.destroyForcibly().onExit().join();
            } catch (InterruptedException error) {
                interrupted = true;
                process.destroyForcibly().onExit().join();
            }
        }
        if (lease != null && lease.isValid()) lease.close();
        if (channel != null) channel.close();
        if (interrupted) Thread.currentThread().interrupt();
    }
}

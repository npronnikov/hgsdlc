package ru.hgd.sdlc.runtime.infrastructure.process;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;

class DefaultProcessExecutionAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    @EnabledOnOs({OS.MAC, OS.LINUX})
    void shellAndGitReceiveOnlyPreparedJobEnvironment() throws Exception {
        var adapter = new DefaultProcessExecutionAdapter(Mockito.mock(WorkerRunProcessStateService.class));
        var git = tempDir.resolve("git");
        Files.writeString(git, """
                #!/bin/sh
                test "$GIT_TERMINAL_PROMPT" = 0 || exit 46
                test -z "${HGSDLC_ENV_CANARY+x}" || exit 47
                exec git --version
                """);
        Assertions.assertTrue(git.toFile().setExecutable(true));
        var script = """
                test -z "${HGSDLC_ENV_CANARY+x}" || exit 41
                test -z "${HGSDLC_SUPERVISOR_NONCE+x}" || exit 42
                /bin/sh -c 'test -z "${HGSDLC_ENV_CANARY+x}" && test -z "${HGSDLC_SUPERVISOR_NONCE+x}"' || exit 45
                test "$PWD" -ef "$JOB_ROOT" || exit 48
                test "$JOB_PARAMETER" = enabled || exit 49
                ./git
                """;
        var result = adapter.execute(new ProcessExecutionPort.ProcessExecutionRequest(
                null, ProcessShells.bashCommand(script), tempDir,
                Map.of("JOB_PARAMETER", "enabled", "JOB_ROOT", tempDir.toString(), "GIT_TERMINAL_PROMPT", "0"),
                10, tempDir.resolve("stdout"), tempDir.resolve("stderr"), false));
        Assertions.assertEquals(0, result.exitCode());
        Assertions.assertTrue(result.stdout().contains("git version"));
    }

    @Test
    void executesCommandAndReadsLogs() throws Exception {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository));
        Path stdout = tempDir.resolve("logs/stdout.log");
        Path stderr = tempDir.resolve("logs/stderr.log");

        ProcessExecutionPort.ProcessExecutionResult result = adapter.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        null,
                        javaCommand("stdout-stderr"),
                        tempDir,
                        5,
                        stdout,
                        stderr,
                        true
                )
        );

        Assertions.assertEquals(0, result.exitCode());
        Assertions.assertEquals("ok", result.stdout());
        Assertions.assertEquals("err", result.stderr());
        Assertions.assertEquals(stdout.toString(), result.stdoutPath());
        Assertions.assertEquals(stderr.toString(), result.stderrPath());
    }

    @Test
    void closesProcessStdinWhenNoInputIsProvided() throws Exception {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository));
        Path stdout = tempDir.resolve("stdin/stdout.log");
        Path stderr = tempDir.resolve("stdin/stderr.log");

        ProcessExecutionPort.ProcessExecutionResult result = adapter.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        null,
                        javaCommand("stdin-eof"),
                        tempDir,
                        2,
                        stdout,
                        stderr,
                        true
                )
        );

        Assertions.assertEquals(0, result.exitCode());
        Assertions.assertEquals("eof", result.stdout());
    }

    @Test
    void appliesRequestEnvironmentToProcess() throws Exception {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository));
        Path stdout = tempDir.resolve("env/stdout.log");
        Path stderr = tempDir.resolve("env/stderr.log");

        ProcessExecutionPort.ProcessExecutionResult result = adapter.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        null,
                        javaCommand("env"),
                        tempDir,
                        Map.of("HGSDLC_ENV_TEST", "enabled"),
                        5,
                        stdout,
                        stderr,
                        true
                )
        );

        Assertions.assertEquals(0, result.exitCode());
        Assertions.assertEquals("enabled", result.stdout());
    }

    @Test
    void windowsThreeElementLoginCommandPreservesBashSemantics() throws Exception {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository), () -> true);
        Path stdout = tempDir.resolve("bash-login/stdout.log");
        Path stderr = tempDir.resolve("bash-login/stderr.log");

        ProcessExecutionPort.ProcessExecutionResult result = adapter.execute(
                new ProcessExecutionPort.ProcessExecutionRequest(
                        null,
                        List.of(
                                ProcessShells.bashExecutable(),
                                "-lc",
                                "printf '%s|%s|%s' \"$0\" \"$#\" \"$(shopt -q login_shell && echo login || echo nonlogin)\""
                        ),
                        tempDir,
                        5,
                        stdout,
                        stderr,
                        false
                )
        );

        Assertions.assertEquals(0, result.exitCode(), result.stderr());
        Assertions.assertEquals("bash|0|login", result.stdout());
    }

    @Test
    void throwsOnTimeout() {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository));
        Path stdout = tempDir.resolve("timeout/stdout.log");
        Path stderr = tempDir.resolve("timeout/stderr.log");

        IOException ex = Assertions.assertThrows(
                IOException.class,
                () -> adapter.execute(
                        new ProcessExecutionPort.ProcessExecutionRequest(
                                UUID.randomUUID(),
                                javaCommand("sleep"),
                                tempDir,
                                1,
                                stdout,
                                stderr,
                                true
                        )
                )
        );
        Assertions.assertTrue(ex.getMessage().contains("Process timeout"));
        Assertions.assertDoesNotThrow(() -> Files.deleteIfExists(stdout));
        Assertions.assertDoesNotThrow(() -> Files.deleteIfExists(stderr));
    }

    @Test
    void interruptingCommandTerminatesItsChildBeforeReturning() throws Exception {
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        DefaultProcessExecutionAdapter adapter = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository));
        ProcessExecutionPort.ProcessExecutionRequest request = new ProcessExecutionPort.ProcessExecutionRequest(
                UUID.randomUUID(), javaCommand("child-parent"), tempDir, 30,
                tempDir.resolve("stdout.log"), tempDir.resolve("stderr.log"), true);
        CompletableFuture<IOException> interrupted = new CompletableFuture<>();
        Thread command = Thread.ofVirtual().start(() -> {
            try {
                adapter.execute(request);
                interrupted.completeExceptionally(new AssertionError("Expected an interrupted process"));
            } catch (IOException ex) {
                Assertions.assertTrue(Thread.currentThread().isInterrupted());
                interrupted.complete(ex);
            }
        });
        ProcessHandle child = null;
        try {
            Path childPid = tempDir.resolve("child.pid");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(childPid) && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            child = ProcessHandle.of(Long.parseLong(Files.readString(childPid))).orElseThrow();
            Assertions.assertTrue(child.isAlive());

            command.interrupt();

            Assertions.assertInstanceOf(InterruptedException.class, interrupted.get(10, TimeUnit.SECONDS).getCause());
            Assertions.assertFalse(child.isAlive(), "the interrupted command left its child running");
        } finally {
            command.interrupt();
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                child.onExit().get(5, TimeUnit.SECONDS);
            }
        }
    }

    private List<String> javaCommand(String mode) {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home")).resolve("bin").resolve("java").toString());
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(ProcessProbe.class.getName());
        command.add(mode);
        return command;
    }

    public static class ProcessProbe {
        public static void main(String[] args) throws Exception {
            String mode = args.length == 0 ? "" : args[0];
            if ("stdout-stderr".equals(mode)) {
                System.out.print("ok");
                System.err.print("err");
                return;
            }
            if ("stdin-eof".equals(mode)) {
                int value = System.in.read();
                System.out.print(value < 0 ? "eof" : "unexpected");
                if (value >= 0) {
                    System.exit(2);
                }
                return;
            }
            if ("env".equals(mode)) {
                System.out.print(System.getenv("HGSDLC_ENV_TEST"));
                return;
            }
            if ("sleep".equals(mode)) {
                Thread.sleep(5_000L);
                return;
            }
            if ("child-parent".equals(mode)) {
                String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                Process child = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                        ProcessProbe.class.getName(), "child").inheritIO().start();
                Path childPid = Files.writeString(Path.of("child.tmp"), Long.toString(child.pid()));
                Files.move(childPid, Path.of("child.pid"), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                child.waitFor();
                return;
            }
            if ("child".equals(mode)) {
                Thread.sleep(30_000L);
                return;
            }
            System.exit(3);
        }
    }
}

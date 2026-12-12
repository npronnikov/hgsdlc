package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in real CLI check; consumes the configured provider's model quota. */
@EnabledIfEnvironmentVariable(named = "HGSDLC_QWEN_REPRO_SOURCE", matches = ".+")
class AcpRealQwenCompletionTest {
    @Test
    void realQwenWaitsForBothBackgroundWorkersAndParentResult() throws Exception {
        Path source = Path.of(System.getenv("HGSDLC_QWEN_REPRO_SOURCE"));
        Path workspace = Files.createTempDirectory("hgsdlc-qwen-completion-").toRealPath();
        Files.createDirectories(workspace.resolve(".qwen/agents"));
        for (String name : List.of("acp-wait-alpha", "acp-wait-beta")) {
            Files.copy(source.resolve(".qwen/agents/" + name + ".md"), workspace.resolve(".qwen/agents/" + name + ".md"));
        }
        Path settings = source.resolve(".qwen/settings.json");
        if (Files.exists(settings)) Files.copy(settings, workspace.resolve(".qwen/settings.json"));
        ObjectMapper mapper = new ObjectMapper();
        ProcessBuilder builder = new ProcessBuilder("qwen", "--acp").directory(workspace.toFile());
        builder.environment().put("NODE_USE_SYSTEM_CA", "1");
        if ("true".equals(System.getenv("HGSDLC_QWEN_REPRO_ALLOW_INSECURE_TLS"))) {
            builder.environment().put("NODE_TLS_REJECT_UNAUTHORIZED", "0");
        }
        Process process = builder.start();
        System.out.println("Real Qwen verification workspace: " + workspace);
        try (var connection = new AcpClientSideConnection(process, workspace, mapper, "qwen");
             var log = new AcpFileLogTurnListener(AcpTurnPolicy.AI_NODE, workspace.resolve("agent.stdout.log"), mapper)) {
            connection.initialize(Duration.ofSeconds(30));
            var session = connection.newSession(workspace, Duration.ofSeconds(30));
            connection.setModel(session.sessionId(), "GLM-4.7(anthropic)", Duration.ofSeconds(30));
            System.out.println("Qwen session/model initialized; testing completion status RPC and prompt");
            AcpClientSideConnection.PromptTurnResult result;
            try {
                result = connection.prompt(session.sessionId(), """
                    This is an isolated ACP lifecycle test. Launch acp-wait-alpha and acp-wait-beta
                    using your Agent tool explicitly with run_in_background=true, in parallel.
                    Do not perform their work yourself. Alpha waits 45 seconds and writes acp-alpha.txt;
                    beta waits 90 seconds and writes acp-beta.txt in the workspace root.
                    Wait for BOTH subagents and consume their results. Only then read both files
                    and write acp-parent.txt containing PARENT_DONE, both results and current UTC time.
                    Never claim completion while a worker is active. Do not modify other files.
                    """, AcpTurnPolicy.AI_NODE, log, Duration.ofMinutes(8));
            } catch (RuntimeException error) {
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    if (cause instanceof ru.hgd.sdlc.application.execution.exception.AcpRuntimeException acp) {
                        System.out.println("ACP diagnostic: " + acp.getErrorCode() + " " + acp.getDetails().keySet());
                    }
                }
                throw error;
            }
            log.done(result.stopReason());
            assertEquals("end_turn", result.stopReason());
            assertTrue(Files.readString(workspace.resolve("acp-alpha.txt")).contains("ALPHA_DONE"));
            assertTrue(Files.readString(workspace.resolve("acp-beta.txt")).contains("BETA_DONE"));
            String parent = Files.readString(workspace.resolve("acp-parent.txt"));
            assertTrue(parent.contains("PARENT_DONE") && parent.contains("ALPHA_DONE") && parent.contains("BETA_DONE"));
            for (String worker : List.of("alpha", "beta")) {
                assertTrue(Files.getLastModifiedTime(workspace.resolve("acp-parent.txt"))
                        .compareTo(Files.getLastModifiedTime(workspace.resolve("acp-" + worker + ".txt"))) >= 0);
            }
        } finally {
            process.descendants().forEach(ProcessHandle::destroy);
            process.destroy();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
            // Never leave materialized provider credentials in a test artifact.
            Files.deleteIfExists(workspace.resolve(".qwen/settings.json"));
        }
    }
}

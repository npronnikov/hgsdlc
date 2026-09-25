package ru.hgd.sdlc.leakrepro;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpJsonRpcClient;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Репро + фикс (wf_68069663 #1): session-операции ACP ограничены дедлайном и не пинят поток.
 *
 * <p>Было (лик): AcpRuntimeAdapter вызывал newSession/loadSession/setModel без Duration;
 * bounded(future, null) не вооружал orTimeout, а await() делал голый join() — живой, но немой
 * агент (ответил initialize и замолчал, например зависший npx) парковал поток ран-степа
 * навечно вместе с ACP-процессом и всем scope оборота. Ограничен по времени был только
 * prompt() (aiTimeoutSeconds). У loadSession bounded-перегрузки не существовало вовсе.
 *
 * <p>Стало (фикс, пинится этим тестом): все session-операции принимают Duration (у loadSession
 * перегрузка добавлена), адаптер передаёт дедлайн на всех четырёх местах из того же источника,
 * что и prompt() — aiTimeoutSeconds (это отдельно пинится в AcpRuntimeAdapterTest строгим
 * verify с Duration.ofSeconds(30)). Дедлайн вооружается на ИСХОДНОМ future в
 * AcpJsonRpcClient.pending: таймаут завершает его исключение и сам удаляет из карты, поэтому
 * после дедлайна pending пуст, а поздний ответ по удалённому id безопасно игнорируется
 * handleResponse (неизвестные id — no-op).
 *
 * <p>«Немой агент» — fake {@link Process}, который читает stdin (запросы реально доставляются),
 * но никогда не пишет в stdout; при необходимости «проговаривается» одним поздним ответом.
 * Дедлайн здесь инжектится напрямую коротким Duration (200ms); в проде на всех местах
 * приходит aiTimeoutSeconds.
 */
class AcpSessionOpsUnboundedJoinLeakReproTest {
    /** Дедлайн теста: короткий, чтобы весь класс укладывался в секунды. */
    private static final long OP_DEADLINE_MS = 200;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path workspaceRoot;

    // ------------------------------------------------------------------
    // Фикс №1a: newSession(cwd, timeout) отваливается ACP_TIMEOUT и освобождает поток
    // ------------------------------------------------------------------

    @Test
    void newSessionFailsFastAtDeadlineAndFreesGuardThread() throws Exception {
        MuteAgentProcess agent = new MuteAgentProcess();
        AcpClientSideConnection connection = new AcpClientSideConnection(agent, workspaceRoot, objectMapper);
        AtomicReference<Throwable> thrownByGuard = new AtomicReference<>();
        Thread guard = new Thread(() -> {
            try {
                // тот же вызов, что в AcpRuntimeAdapter.executeNodeTurn, но теперь с Duration
                connection.newSession(workspaceRoot, Duration.ofMillis(OP_DEADLINE_MS));
            } catch (Throwable t) {
                thrownByGuard.set(t);
            }
        }, "leak-fix-newsession-guard");
        guard.setDaemon(true);
        try {
            long startedAt = System.nanoTime();
            guard.start();
            assertTrue(agent.awaitRequestCount(1, Duration.ofSeconds(2)),
                    "немой агент должен был получить session/new — это не транспортный сбой, агент просто молчит");

            assertGuardFreedWithAcpTimeout(guard, thrownByGuard);
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            assertTrue(elapsedMs < 3000, "дедлайн срабатывает быстро, а висел " + elapsedMs + "ms");
            assertTrue(pendingOf(connection).isEmpty(),
                    "после таймаута pending пуст: исходный future завершён и удалён, а не висит в карте");
        } finally {
            agent.kill();
            forceCompletePending(connection);
            joinQuietly(guard, 3000);
            connection.close();
        }
    }

    // ------------------------------------------------------------------
    // Фикс №1b: setModel(sessionId, model, timeout) отваливается ACP_TIMEOUT
    // ------------------------------------------------------------------

    @Test
    void setModelFailsFastAtDeadlineAndFreesGuardThread() throws Exception {
        MuteAgentProcess agent = new MuteAgentProcess();
        AcpClientSideConnection connection = new AcpClientSideConnection(agent, workspaceRoot, objectMapper);
        AtomicReference<Throwable> thrownByGuard = new AtomicReference<>();
        Thread guard = new Thread(() -> {
            try {
                // тот же вызов, что в AcpRuntimeAdapter.selectModel: modelViaConfigOption=false
                // на свежем соединении -> ветка session/set_model, но уже с Duration
                connection.setModel("session-1", "opus", Duration.ofMillis(OP_DEADLINE_MS));
            } catch (Throwable t) {
                thrownByGuard.set(t);
            }
        }, "leak-fix-setmodel-guard");
        guard.setDaemon(true);
        try {
            guard.start();
            assertTrue(agent.awaitRequestCount(1, Duration.ofSeconds(2)),
                    "немой агент должен был получить session/set_model");

            assertGuardFreedWithAcpTimeout(guard, thrownByGuard);
            assertTrue(pendingOf(connection).isEmpty(),
                    "после таймаута pending пуст и для session/set_model");
        } finally {
            agent.kill();
            forceCompletePending(connection);
            joinQuietly(guard, 3000);
            connection.close();
        }
    }

    // ------------------------------------------------------------------
    // Фикс №1c: bounded-перегрузка loadSession существует и работает
    // ------------------------------------------------------------------

    @Test
    void loadSessionHasBoundedOverloadAndFailsFastAtDeadline() throws Exception {
        // структурный пин: у loadSession появилась перегрузка с Duration
        boolean boundedOverloadExists = Arrays.stream(AcpClientSideConnection.class.getMethods())
                .anyMatch(m -> m.getName().equals("loadSession")
                        && Arrays.asList(m.getParameterTypes()).contains(Duration.class));
        assertTrue(boundedOverloadExists,
                "loadSession обязан предлагать bounded-перегрузку с Duration");

        MuteAgentProcess agent = new MuteAgentProcess();
        AcpClientSideConnection connection = new AcpClientSideConnection(agent, workspaceRoot, objectMapper);
        AtomicReference<Throwable> thrownByGuard = new AtomicReference<>();
        Thread guard = new Thread(() -> {
            try {
                // тот же вызов, что в AcpRuntimeAdapter.loadSessionModels/executeAskTurn
                connection.loadSession(workspaceRoot, "session-1", Duration.ofMillis(OP_DEADLINE_MS));
            } catch (Throwable t) {
                thrownByGuard.set(t);
            }
        }, "leak-fix-loadsession-guard");
        guard.setDaemon(true);
        try {
            guard.start();
            assertTrue(agent.awaitRequestCount(1, Duration.ofSeconds(2)),
                    "немой агент должен был получить session/load");

            assertGuardFreedWithAcpTimeout(guard, thrownByGuard);
            assertTrue(pendingOf(connection).isEmpty(),
                    "после таймаута pending пуст и для session/load");
        } finally {
            agent.kill();
            forceCompletePending(connection);
            joinQuietly(guard, 3000);
            connection.close();
        }
    }

    // ------------------------------------------------------------------
    // Бонус-лик: остатка в pending больше нет, поздний ответ по удалённому id — no-op
    // ------------------------------------------------------------------

    @Test
    void timedOutCallLeavesNoPendingResidueAndLateResponseIsIgnored() throws Exception {
        MuteAgentProcess agent = new MuteAgentProcess();
        AcpClientSideConnection connection = new AcpClientSideConnection(agent, workspaceRoot, objectMapper);
        try {
            AcpRuntimeException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    AcpRuntimeException.class,
                    () -> connection.newSession(workspaceRoot, Duration.ofMillis(OP_DEADLINE_MS))
            );
            assertEquals("ACP_TIMEOUT", ex.getErrorCode());
            assertTrue(agent.awaitRequestCount(1, Duration.ofSeconds(2)));

            ConcurrentHashMap<Long, CompletableFuture<JsonNode>> pending = pendingOf(connection);
            assertTrue(pending.isEmpty(),
                    "исходный future в pending обязан завершиться по таймауту и удалиться из карты");

            // «немой агент» внезапно отвечает — уже ПОСЛЕ дедлайна и удаления id из pending.
            // handleResponse обязан терпеть неизвестные id: no-op без исключений и новых записей.
            long staleId = objectMapper.readTree(agent.requestLine(0)).path("id").asLong();
            ObjectNode late = objectMapper.createObjectNode();
            late.put("jsonrpc", "2.0");
            late.put("id", staleId);
            late.set("result", objectMapper.createObjectNode().put("sessionId", "late-arrival"));
            agent.speakLate(objectMapper.writeValueAsString(late));

            Thread.sleep(300);
            assertTrue(pending.isEmpty(), "поздний ответ по удалённому id не должен ничего регистрировать");
            assertTrue(connection.isAlive(), "stdin-обработчик пережил поздний ответ без сбоев");
        } finally {
            agent.kill();
            forceCompletePending(connection);
            connection.close();
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** Гвард освобождён дедлайном (а не смертью процесса) с ACP_TIMEOUT — ровно то, чего не было до фикса. */
    private static void assertGuardFreedWithAcpTimeout(Thread guard, AtomicReference<Throwable> thrownByGuard) {
        assertTrue(joinQuietly(guard, 3000),
                "поток-охранник освобождён дедлайном операции, а не смертью процесса");
        Throwable failure = thrownByGuard.get();
        assertTrue(failure instanceof AcpRuntimeException,
                "операция завершилась AcpRuntimeException, а не висит: " + failure);
        assertEquals("ACP_TIMEOUT", ((AcpRuntimeException) failure).getErrorCode(),
                "дедлайн session-операции маппится в ACP_TIMEOUT");
    }

    private static boolean joinQuietly(Thread thread, long timeoutMillis) {
        try {
            thread.join(timeoutMillis);
            return !thread.isAlive();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return !thread.isAlive();
        }
    }

    /** pending-карта AcpJsonRpcClient через рефлексию: доступного аксессора нет. */
    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<Long, CompletableFuture<JsonNode>> pendingOf(
            AcpClientSideConnection connection
    ) throws Exception {
        Field clientField = AcpClientSideConnection.class.getDeclaredField("client");
        clientField.setAccessible(true);
        AcpJsonRpcClient client = (AcpJsonRpcClient) clientField.get(connection);
        Field pendingField = AcpJsonRpcClient.class.getDeclaredField("pending");
        pendingField.setAccessible(true);
        return (ConcurrentHashMap<Long, CompletableFuture<JsonNode>>) pendingField.get(client);
    }

    /** Страховка teardown: завершить всё, что могло остаться в pending, чтобы не течь в JVM теста. */
    private static void forceCompletePending(AcpClientSideConnection connection) {
        try {
            for (CompletableFuture<JsonNode> future : pendingOf(connection).values()) {
                future.completeExceptionally(new IllegalStateException("leak-repro teardown"));
            }
        } catch (Exception ignored) {
            // соединение уже закрыто — нечего подчищать
        }
    }

    /**
     * Живой, но немой агент: drain-поток читает stdin и записывает запросы, в stdout не пишется
     * (stdout-обработчик клиента не срабатывает), пока тест явно не «заговорит» поздним ответом
     * через {@link #speakLate(String)}. Аналог зависшего npx-моста, который ответил initialize
     * и замолчал. «Смерть» агента = закрытие пайпов -> EOF по stdout.
     */
    private static final class MuteAgentProcess extends Process {
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput;
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput;
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private final List<String> receivedRequests = new CopyOnWriteArrayList<>();
        private final Thread muteReader;
        private volatile boolean alive = true;

        MuteAgentProcess() throws IOException {
            clientInput = new PipedInputStream(agentToClient);
            agentInput = new PipedInputStream(clientToAgent);
            muteReader = new Thread(this::drainAndStayMute, "mute-acp-agent");
            muteReader.setDaemon(true);
            muteReader.start();
        }

        private void drainAndStayMute() {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(agentInput, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    receivedRequests.add(line);
                    // намеренно НЕ отвечаем: процесс жив, запрос получен, ответа не будет
                }
            } catch (IOException ignored) {
                // пайп закрыт при teardown
            }
        }

        boolean awaitRequestCount(int count, Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (receivedRequests.size() < count && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            return receivedRequests.size() >= count;
        }

        String requestLine(int index) {
            return receivedRequests.get(index);
        }

        /** Поздний ответ клиенту по уже отработанному (удалённому из pending) id. */
        void speakLate(String line) throws IOException {
            agentToClient.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            agentToClient.flush();
        }

        /** Смерть агента: EOF по stdout. */
        void kill() {
            alive = false;
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            while (alive) {
                Thread.sleep(10);
            }
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (alive && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            return !alive;
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("mute ACP agent still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            kill();
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4646L;
        }
    }
}

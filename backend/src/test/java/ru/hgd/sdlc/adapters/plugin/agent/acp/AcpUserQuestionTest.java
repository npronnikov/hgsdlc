package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpUserQuestion;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ask_user_question qwen-code приходит как session/request_permission с
 * {@code _meta.qwenInteractionKind = user_question}: слушатель получает вопросы, ответ уходит
 * агенту асинхронно (поток чтения не блокируется), без слушателя — прежняя политика хода.
 */
class AcpUserQuestionTest {
    private static final String QUESTION_REQUEST = """
            {"jsonrpc":"2.0","id":501,"method":"session/request_permission","params":{
              "sessionId":"session-1",
              "toolCall":{"toolCallId":"call-7","title":"AskUserQuestion","_meta":{
                "toolName":"ask_user_question","qwenInteractionKind":"user_question",
                "qwenQuestions":[{"header":"Тесты","question":"Где хранить тесты?","multiSelect":false,
                  "options":[{"label":"tests/","description":"Отдельный каталог"},{"label":"Рядом","description":"Рядом с кодом"}]}]}},
              "options":[{"optionId":"proceed_once","name":"Submit","kind":"allow_once"},
                         {"optionId":"cancel","name":"Cancel","kind":"reject_once"}]}}
            """.replace("\n", "");

    private static final String READ_REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":502,\"method\":\"session/request_permission\","
            + "\"params\":{\"sessionId\":\"session-1\",\"toolCall\":{\"toolCallId\":\"call-8\",\"title\":\"Read\","
            + "\"kind\":\"read\"},\"options\":[{\"optionId\":\"proceed_once\",\"name\":\"Allow\",\"kind\":\"allow_once\"},"
            + "{\"optionId\":\"cancel\",\"name\":\"Reject\",\"kind\":\"reject_once\"}]}}";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path workspaceRoot;

    @Test
    void questionReachesListenerAndAnswerIsSentAsynchronously() throws Exception {
        QuestionProcess process = new QuestionProcess(objectMapper);
        AtomicReference<AcpUserQuestion> asked = new AtomicReference<>();
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();
        AcpTurnListener listener = new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.ASK_AGENT;
            }

            @Override
            public CompletionStage<Map<String, String>> onUserQuestion(AcpUserQuestion question) {
                asked.set(question);
                // отвечаем из другого потока, как пользователь через REST
                CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS)
                        .execute(() -> answer.complete(Map.of("0", "tests/")));
                return answer;
            }
        };
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "plan", AcpTurnPolicy.ASK_AGENT, listener, Duration.ofSeconds(5));
        }
        process.assertNoFailure();

        assertThat(asked.get().toolCallId()).isEqualTo("call-7");
        AcpUserQuestion.Question question = asked.get().questions().get(0);
        assertThat(question.header()).isEqualTo("Тесты");
        assertThat(question.question()).isEqualTo("Где хранить тесты?");
        assertThat(question.options()).extracting(AcpUserQuestion.Option::label).containsExactly("tests/", "Рядом");
        JsonNode result = process.permissionResponse.get().path("result");
        assertThat(result.path("outcome").path("outcome").asText()).isEqualTo("selected");
        assertThat(result.path("outcome").path("optionId").asText()).isEqualTo("proceed_once");
        assertThat(result.path("answers").path("0").asText()).isEqualTo("tests/");
    }

    @Test
    void skippedQuestionIsCancelled() throws Exception {
        QuestionProcess process = new QuestionProcess(objectMapper);
        AcpTurnListener listener = new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.REPO_CHAT;
            }

            @Override
            public CompletionStage<Map<String, String>> onUserQuestion(AcpUserQuestion question) {
                return CompletableFuture.completedFuture(null);
            }
        };
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "edit", AcpTurnPolicy.REPO_CHAT, listener, Duration.ofSeconds(5));
        }
        process.assertNoFailure();
        JsonNode result = process.permissionResponse.get().path("result");
        assertThat(result.path("outcome").path("outcome").asText()).isEqualTo("cancelled");
        assertThat(result.has("answers")).isFalse();
    }

    @Test
    void withoutQuestionSupportPolicyDecidesAsBefore() throws Exception {
        QuestionProcess aiNode = new QuestionProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(aiNode, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "ai", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(5));
        }
        aiNode.assertNoFailure();
        assertThat(aiNode.permissionResponse.get().path("result").path("outcome").path("optionId").asText())
                .isEqualTo("proceed_once");

        QuestionProcess ask = new QuestionProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(ask, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(5));
        }
        ask.assertNoFailure();
        assertThat(ask.permissionResponse.get().path("result").path("outcome").path("outcome").asText())
                .isEqualTo("cancelled");
    }

    @Test
    void repoChatPlanRejectsSideEffectToolInsteadOfCancellingTurn() throws Exception {
        QuestionProcess plan = new QuestionProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(plan, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "plan", AcpTurnPolicy.REPO_CHAT_PLAN, null, Duration.ofSeconds(5));
        }
        plan.assertNoFailure();
        JsonNode outcome = plan.permissionResponse.get().path("result").path("outcome");
        assertThat(outcome.path("outcome").asText()).isEqualTo("selected");
        assertThat(outcome.path("optionId").asText()).isEqualTo("cancel");
    }

    @Test
    void repoChatPlanAllowsReadOnlyToolKinds() throws Exception {
        QuestionProcess plan = new QuestionProcess(objectMapper, READ_REQUEST);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(plan, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "plan", AcpTurnPolicy.REPO_CHAT_PLAN, null, Duration.ofSeconds(5));
        }
        plan.assertNoFailure();
        assertThat(plan.permissionResponse.get().path("result").path("outcome").path("optionId").asText())
                .isEqualTo("proceed_once");
    }

    /** Фейковый агент: на prompt шлёт вопрос, ждёт ответа клиента и завершает ход. */
    private static final class QuestionProcess extends Process {
        private final ObjectMapper objectMapper;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final AtomicReference<JsonNode> permissionResponse = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private volatile boolean alive = true;

        private final String request;

        QuestionProcess(ObjectMapper objectMapper) throws IOException {
            this(objectMapper, QUESTION_REQUEST);
        }

        QuestionProcess(ObjectMapper objectMapper, String request) throws IOException {
            this.objectMapper = objectMapper;
            this.request = request;
            this.agentThread = new Thread(this::serve, "fake-acp-question-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void serve() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                JsonNode prompt = objectMapper.readTree(reader.readLine());
                writeLine(writer, request);
                permissionResponse.set(objectMapper.readTree(reader.readLine()));
                writeLine(writer, "{\"jsonrpc\":\"2.0\",\"id\":" + prompt.path("id").asLong()
                        + ",\"result\":{\"stopReason\":\"end_turn\"}}");
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        private static void writeLine(BufferedWriter writer, String value) throws IOException {
            writer.write(value);
            writer.write('\n');
            writer.flush();
        }

        void assertNoFailure() throws Exception {
            agentThread.join(2000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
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
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 5555L;
        }
    }
}

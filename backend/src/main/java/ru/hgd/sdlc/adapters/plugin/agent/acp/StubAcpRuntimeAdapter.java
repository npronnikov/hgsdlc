package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * E2E-заглушка {@link AcpRuntimePort} (профиль {@code e2e}).
 *
 * <p>Реальный {@link AcpRuntimeAdapter} поднимает долгоживущий ACP-процесс кодинг-агента
 * и выполняет JSON-RPC handshake — это не нужно и не работает в e2e: стенд гоняется без
 * установленного CLI агента. Эта заглушка имитирует <em>успешный</em> turn без процесса
 * и протокола, позволяя ai-ноде детерминированно дойти до {@code on_success} → terminal.
 *
 * <p>Текст/модели возвращаются минимальные: e2e-фикстуры используют static routing и не
 * объявляют {@code produced_artifacts}/{@code expected_mutations}, поэтому потребителям
 * результата (session/model assignment, step-summary extraction) достаточно пустых
 * значений — {@code modelSelection == null} фолбэчится на {@code node.getModel()},
 * отсутствие step-summary для static-рутина не фатально.
 */
@Component
@Profile("e2e")
public class StubAcpRuntimeAdapter implements AcpRuntimePort {

    private static final String STUB_STOP_REASON = "end_turn";
    private static final String STUB_NODE_TURN_TEXT =
            "[e2e stub acp runtime] node turn completed without invoking a coding agent";
    private static final String STUB_ASK_TURN_TEXT =
            "[e2e stub acp runtime] ask turn completed without invoking a coding agent";

    /**
     * Deterministic fake ACP session id stamped onto every AI node execution in the
     * e2e profile. The real adapter obtains it from the agent's JSON-RPC handshake;
     * the stub skips the protocol but still needs a non-null value so downstream
     * consumers keying off {@code NodeExecution.agentSessionId} — notably gate-ask,
     * which resolves its upstream session via {@code findAvailableAiSessionExecutions} —
     * work without a real coding agent. Harmless everywhere else: the stub ignores it
     * on ask turns / model load / cancel.
     */
    private static final String STUB_SESSION_ID = "e2e-stub-session";
    private static final String CLARIFICATION_SCENARIO = "E2E_SCENARIO_TWO_CLARIFICATIONS";
    private final ConcurrentMap<UUID, String> firstClarificationAnswers = new ConcurrentHashMap<>();

    @Override
    public AcpTurnResult executeNodeTurn(NodeTurnRequest request) {
        writeTurnLogs(request.stdoutPath(), request.stderrPath(), "node turn completed\n");
        String instruction = request.node().getInstruction();
        if (instruction != null && CLARIFICATION_SCENARIO.equals(instruction.strip())) {
            return executeClarificationScenario(request);
        }
        if (request.clarificationTurn() != null) {
            request.clarificationTurn().onSessionReady().accept(STUB_SESSION_ID);
        }
        return new AcpTurnResult(STUB_SESSION_ID, null, STUB_STOP_REASON, STUB_NODE_TURN_TEXT);
    }

    private AcpTurnResult executeClarificationScenario(NodeTurnRequest request) {
        TurnContinuation turn = request.clarificationTurn();
        if (turn == null) throw new IllegalStateException("Expected AI clarification to be enabled");
        UUID executionId = request.execution().getId();
        String sessionId = STUB_SESSION_ID + "-" + executionId;
        String nodeId = request.execution().getNodeId();
        int attempt = request.execution().getAttemptNo();
        Path root = request.runWorkspaceRoot();
        Path attemptPath = Path.of(".hgsdlc", "nodes", nodeId, "attempt-" + attempt);
        Path formPath = attemptPath.resolve("clarification/questions.form.json");
        Path summaryPath = attemptPath.resolve("step-summary.json");
        turn.onSessionReady().accept(sessionId);
        try {
            switch (turn.turnNo()) {
                case 1 -> {
                    String prompt = Files.readString(request.promptPath());
                    if (!prompt.contains(formPath.toString()) || !prompt.contains(summaryPath.toString())) {
                        throw new IllegalStateException("Prompt is missing the clarification paths");
                    }
                    writeQuestion(root.resolve(formPath), "duplicate_request", "What should happen on a duplicate request?");
                }
                case 2 -> {
                    requireResume(request, sessionId, "Return existing request");
                    firstClarificationAnswers.put(executionId, turn.reply());
                    writeQuestion(root.resolve(formPath), "notification", "Who should receive the notification?");
                }
                case 3 -> {
                    requireResume(request, sessionId, "Owner only");
                    String firstAnswer = firstClarificationAnswers.remove(executionId);
                    if (firstAnswer == null) throw new IllegalStateException("First answer missing from ACP session");
                    Files.writeString(root.resolve(attemptPath).resolve("clarification-result.txt"),
                            firstAnswer + "\n" + turn.reply() + "\n");
                }
                default -> throw new IllegalStateException("Unexpected ACP turn: " + turn.turnNo());
            }
            String outcome = turn.turnNo() == 3 ? "\"status\":\"done\""
                    : "\"status\":\"needs_input\",\"clarification\":{\"form_path\":\"clarification/questions.form.json\"}";
            Files.writeString(root.resolve(summaryPath),
                    "{\"step_id\":\"%s\",\"attempt\":%d,\"actions\":[],%s}".formatted(nodeId, attempt, outcome));
        } catch (IOException e) {
            throw new IllegalStateException("Could not write E2E clarification output", e);
        }
        return new AcpTurnResult(sessionId, null, STUB_STOP_REASON, STUB_NODE_TURN_TEXT);
    }

    private static void requireResume(NodeTurnRequest request, String sessionId, String answer) {
        if (request.sessionOperation() != AcpSessionOperation.LOAD_SESSION || !sessionId.equals(request.sessionId())
                || !answer.equals(request.clarificationTurn().reply())) {
            throw new IllegalStateException("Expected answer in the same ACP session");
        }
    }

    private static void writeQuestion(Path path, String field, String label) throws IOException {
        Files.writeString(path, """
                {"kind":"human-form","version":"1","title":"Implementation question","fields":[
                  {"id":"%s","type":"text","label":"%s","required":true,"value":null}
                ]}
                """.formatted(field, label));
    }

    @Override
    public AcpTurnResult executeAskTurn(AskTurnRequest request, AcpTurnListener listener) {
        writeTurnLogs(request.stdoutPath(), request.stderrPath(), "ask turn completed\n");
        return new AcpTurnResult(null, null, STUB_STOP_REASON, STUB_ASK_TURN_TEXT);
    }

    @Override
    public void cancelTurn(CancelTurnRequest request) {
        // no-op: фонового ACP-процесса нет, нечего отменять.
    }

    @Override
    public AcpSessionModels loadSessionModels(SessionModelsRequest request) {
        return new AcpSessionModels(List.of(), null);
    }

    /**
     * Реальный агент пишет stdout/stderr в эти пути; часть пайплайна
     * (token-usage capture) ожидает, что файлы существуют. Создаём их, чтобы
     * сохранить инвариант; ошибка записи логов не должна валить e2e-turn.
     */
    private static void writeTurnLogs(Path stdoutPath, Path stderrPath, String stdoutLine) {
        if (stdoutPath != null) {
            try {
                if (stdoutPath.getParent() != null) {
                    Files.createDirectories(stdoutPath.getParent());
                }
                Files.writeString(stdoutPath, stdoutLine);
            } catch (IOException ignored) {
                // stdout — вспомогательный артефакт; сбой записи не критичен для e2e.
            }
        }
        if (stderrPath != null) {
            try {
                if (stderrPath.getParent() != null) {
                    Files.createDirectories(stderrPath.getParent());
                }
                Files.writeString(stderrPath, "");
            } catch (IOException ignored) {
                // аналогично stdout.
            }
        }
    }
}

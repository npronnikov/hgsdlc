package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunWorkspacePort;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Flow;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.AcpProcessPort;
import ru.hgd.sdlc.worker.application.port.out.AcpProcessPort.TurnProcess;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort.Point;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

@Service
public class AcpTurnRunner {
    private final AcpProcessPort processes;
    private final RunWorkspacePort workspace;
    private final RunStateTxService tx;
    private final RunRepositoryPort runs;
    private final ExecutionCheckpointPort barriers;
    private final RunEventPort trace;

    public AcpTurnRunner(AcpProcessPort processes, RunWorkspacePort workspace, RunStateTxService tx,
                         RunRepositoryPort runs, ExecutionCheckpointPort barriers, RunEventPort trace) {
        this.processes = processes;
        this.workspace = workspace;
        this.tx = tx;
        this.runs = runs;
        this.barriers = barriers;
        this.trace = trace;
    }

    public boolean run(LabRunEntity run, Assignment expected, LocalRunAdmission.Slot slot) throws IOException, InterruptedException {
        UUID tick = UUID.randomUUID();
        boolean command = run.position() == LabRunEntity.Position.COMMAND;
        UUID runId = run.id();
        TurnProcess process = processes.start(run, tick, workspace.path(run), command);
        try (process) {
            if (command) {
                RunStateTxService.Attempt permit = permit(run, expected, slot, tick, null);
                if (permit == null) return false;
                int exitCode = process.executeCommand();
                trace.record(runId, "COMMAND_RESULT", Integer.toString(exitCode));
                if (exitCode != 0) {
                    tx.failCommand(run.id(), expected, permit, exitCode);
                    return false;
                }
                return tx.finish(run, expected, permit, null, null);
            }
            process.initialize();
            UUID session = openSession(run, process);
            RunStateTxService.Attempt permit = permit(run, expected, slot, tick, session);
            if (permit == null) return false;
            String question = prompt(run, session, process);
            if (question == null && run.position() == LabRunEntity.Position.AI1 && run.flow() == Flow.FOLLOWUP) {
                if (!tx.advanceAdjacent(run, expected, permit)) return false;
                barriers.hit(Point.BETWEEN_AI_NODES, run.id());
                slot.check();
                run = runs.get(run.id());
                session = run.sessionMode() == LabRunEntity.SessionMode.SHARED_RUN_SESSION ? session : openSession(run, process);
                permit = permit(run, expected, slot, tick, session);
                if (permit == null) return false;
                question = prompt(run, session, process);
            }
            Kind gate = question != null ? Kind.CLARIFICATION
                    : run.position() == LabRunEntity.Position.AI2 ? Kind.HUMAN_APPROVAL : Kind.HUMAN_INPUT;
            String instruction = switch (gate) {
                case CLARIFICATION -> question;
                case HUMAN_INPUT -> "Передайте содержимое requirements.md";
                case HUMAN_APPROVAL -> "Проверьте app/src/result.txt и подтвердите результат";
            };
            tx.finish(run, expected, permit, gate, instruction);
            barriers.hit(Point.BEFORE_PROCESS_EXIT, run.id());
            // A remote API may have accepted the answer while the old process was draining.
            return true;
        } finally {
            if (!process.isAlive()) trace.record(runId, "PROCESS_EXITED", tick.toString());
        }
    }

    private RunStateTxService.Attempt permit(LabRunEntity run, Assignment expected, LocalRunAdmission.Slot slot, UUID tick,
                                             UUID session) throws InterruptedException {
        if (session != null) trace.record(run.id(), "ACP_SESSION_READY", session.toString());
        barriers.hit(Point.AFTER_SESSION, run.id());
        slot.check();
        RunStateTxService.Attempt permit = tx.begin(run, expected, tick, session);
        if (permit != null) {
            barriers.hit(Point.AFTER_BEGIN_COMMIT, run.id());
            slot.check();
        }
        return permit;
    }

    private String prompt(LabRunEntity run, UUID session, TurnProcess process) throws IOException, InterruptedException {
        process.prompt(session, run.position(), run.context());
        trace.record(run.id(), "ACP_RESULT", run.position().name());
        barriers.hit(Point.AFTER_AGENT_WRITE, run.id());
        return process.clarification();
    }

    private UUID openSession(LabRunEntity run, TurnProcess process) throws IOException, InterruptedException {
        UUID session = run.sharedSession();
        if (run.attemptId() != null) {
            session = runs.session(run.attemptId());
        }
        if (session == null) return process.createSession();
        process.loadSession(session);
        return session;
    }
}

package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunWorkspacePort;
import org.springframework.transaction.TransactionException;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort.Point;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

@Service
public class RunTickService {
    private static final Logger log = LoggerFactory.getLogger(RunTickService.class);
    private final WorkerRegistryService registry;
    private final RunRepositoryPort runs;
    private final GateRepositoryPort gates;
    private final RunStateTxService tx;
    private final RunWorkspacePort workspace;
    private final AcpTurnRunner acp;
    private final RunEffectService effects;
    private final ExecutionCheckpointPort barriers;
    private final RunEventPort trace;

    public RunTickService(WorkerRegistryService registry, RunRepositoryPort runs, GateRepositoryPort gates,
                          RunStateTxService tx, RunWorkspacePort workspace, AcpTurnRunner acp,
                          RunEffectService effects, ExecutionCheckpointPort barriers, RunEventPort trace) {
        this.registry = registry;
        this.runs = runs;
        this.gates = gates;
        this.tx = tx;
        this.workspace = workspace;
        this.acp = acp;
        this.effects = effects;
        this.barriers = barriers;
        this.trace = trace;
    }

    /**
     * IOException and runtime failures are logged and passed to settleFailure on this worker thread.
     * Interruption ends the tick. LocalRunAdmission releases its slot in finally.
     */
    public boolean tick(UUID id, Assignment expected, LocalRunAdmission.Slot slot) {
        try {
            slot.check();
            if (!registry.local(id, expected)) return false;
            LabRunEntity run = runs.get(id);
            if (!runs.matches(run, expected)) return false;
            trace.record(id, "TICK_STARTED", run.status().name());
            return switch (run.status()) {
                case CREATED -> prepare(run, expected, slot);
                case QUEUED -> run.gateId() != null
                        ? applyGate(run, expected, slot) : acp.run(run, expected, slot);
                case WAITING_PUBLISH -> {
                    effects.publish(run, expected, slot);
                    yield false;
                }
                default -> false;
            };
        } catch (InterruptedException stopped) {
            Thread.interrupted();
            return false;
        } catch (IOException | RuntimeException failure) {
            log.warn("Run {} tick failed", id, failure);
            settleFailure(id, expected, slot, failure);
            return false;
        }
    }

    /**
     * Persists FAILED for preparation, CRASHED for active delivery, or PUBLISH_FAILED for publication.
     * A queued start stays QUEUED with START_INCOMPLETE. Database/transaction failures retry every 500 ms
     * while holding the local slot until reconciliation succeeds or Stop/shutdown interrupts the worker.
     */
    private void settleFailure(UUID id, Assignment expected, LocalRunAdmission.Slot slot, Exception failure) {
        String detail = failure instanceof DataAccessException || failure instanceof TransactionException
                ? "Database outcome required reconciliation" : failure.getClass().getSimpleName() + ": " + failure.getMessage();
        for (;;) {
            try {
                tx.executionFailure(id, expected, detail);
                return;
            } catch (DataAccessException | TransactionException unavailable) {
                // Keep the local reservation until the durable state can be read and reconciled.
                try {
                    slot.check();
                    Thread.sleep(500);
                } catch (InterruptedException stopped) {
                    Thread.interrupted();
                    return;
                }
            }
        }
    }

    private boolean prepare(LabRunEntity run, Assignment expected, LocalRunAdmission.Slot slot) throws IOException, InterruptedException {
        var bases = workspace.prepare(run, runs.repositorySources(run.id()), slot::check);
        barriers.hit(Point.BEFORE_WORKSPACE_COMMIT, run.id());
        slot.check();
        boolean ready = tx.workspaceReady(run, expected, bases);
        barriers.hit(Point.AFTER_WORKSPACE_COMMIT, run.id());
        return ready;
    }

    private boolean applyGate(LabRunEntity run, Assignment expected, LocalRunAdmission.Slot slot)
            throws IOException, InterruptedException {
        var gate = gates.get(run.gateId());
        var input = gate.decision() == Decision.APPROVE ? null : gates.input(gate.id());
        barriers.hit(Point.BEFORE_GATE_APPLY, run.id());
        slot.check();
        if (gate.decision() == Decision.SUBMIT_INPUT) {
            workspace.writeInput(run, gate.id(), input.bytes(), input.digest());
            trace.record(run.id(), "GATE_FILE_WRITTEN", gate.id().toString());
            barriers.hit(Point.AFTER_GATE_WRITE, run.id());
        }
        return tx.applyGate(run, expected, gate, input == null ? null : new String(input.bytes(), StandardCharsets.UTF_8),
                input == null ? null : input.digest());
    }
}

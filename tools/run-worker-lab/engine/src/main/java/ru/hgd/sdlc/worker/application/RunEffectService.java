package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import java.nio.file.Path;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunWorkspacePort;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.RunPublicationPort;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort;
import ru.hgd.sdlc.worker.application.port.out.FixtureRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

@Service
public class RunEffectService {
    private final RunStateTxService tx;
    private final RunRepositoryPort runs;
    private final RunWorkspacePort workspace;
    private final FixtureRepositoryPort fixtures;
    private final RunPublicationPort git;
    private final ExecutionCheckpointPort barriers;
    private final RunEventPort trace;

    public RunEffectService(RunStateTxService tx, RunRepositoryPort runs, RunWorkspacePort workspace, FixtureRepositoryPort fixtures,
                            RunPublicationPort git, ExecutionCheckpointPort barriers, RunEventPort trace) {
        this.tx = tx;
        this.runs = runs;
        this.workspace = workspace;
        this.fixtures = fixtures;
        this.git = git;
        this.barriers = barriers;
        this.trace = trace;
    }

    public void publish(LabRunEntity run, Assignment expected, LocalRunAdmission.Slot slot) throws IOException, InterruptedException {
        for (String alias : fixtures.aliases()) {
            slot.check();
            Path repo = workspace.path(run).resolve(alias);
            String ref = "refs/heads/lab/" + run.id();
            Path origin = fixtures.origin(alias);
            LabRunEntity.Effect effect = runs.effect(run.id(), alias);
            if (effect == null) {
                String wanted = git.prepareCommit(repo, run.id());
                String previous = git.readRemote(repo, origin, ref);
                if (!previous.isEmpty()) git.requireAncestor(repo, previous, wanted);
                effect = tx.authorizePublish(run.id(), expected, alias, wanted, previous);
                if (effect == null) return;
            }
            if (effect.state().equals("CONFIRMED")) continue;
            String actual = git.readRemote(repo, origin, ref);
            if (!actual.equals(effect.wanted())) {
                if (!actual.equals(effect.previous())) throw new IOException("Remote ref changed: " + alias);
                slot.check();
                git.pushFixture(repo, origin, ref, effect.previous(), effect.wanted());
                trace.record(run.id(), "GIT_PUSH_RETURNED", alias);
                barriers.hit(ExecutionCheckpointPort.Point.AFTER_GIT_PUSH, run.id());
                if (!git.readRemote(repo, origin, ref).equals(effect.wanted())) throw new IOException("Push result is unverified");
            }
            tx.confirmPublish(run.id(), expected, alias);
        }
    }
}

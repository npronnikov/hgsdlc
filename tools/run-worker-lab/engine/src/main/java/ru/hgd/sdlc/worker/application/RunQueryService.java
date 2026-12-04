package ru.hgd.sdlc.worker.application;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.WorkerRoutingPort;
import ru.hgd.sdlc.worker.application.port.out.RunWorkspacePort;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.application.port.in.ExecutionQueryPort;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;
import ru.hgd.sdlc.worker.application.port.out.GateReviewRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

/**
 * Query errors propagate to the REST caller. LabErrorHandlerAdapter maps domain and path errors,
 * while Spring Boot handles unhandled database and local I/O failures as HTTP 500.
 */
@Service
public class RunQueryService implements ExecutionQueryPort {
    private final RunRepositoryPort runs;
    private final GateRepositoryPort gates;
    private final GateReviewRepositoryPort reviews;
    private final WorkerRegistryService registry;
    private final WorkerRoutingPort routing;
    private final RunWorkspacePort workspace;
    private final RunEventPort trace;

    public RunQueryService(RunRepositoryPort runs, GateRepositoryPort gates, GateReviewRepositoryPort reviews,
                           WorkerRegistryService registry, WorkerRoutingPort routing,
                           RunWorkspacePort workspace, RunEventPort trace) {
        this.runs = runs;
        this.gates = gates;
        this.reviews = reviews;
        this.registry = registry;
        this.routing = routing;
        this.workspace = workspace;
        this.trace = trace;
    }

    /** Database read failures propagate to the default HTTP 500 response. */
    @Override
    public List<LabRunEntity> listRuns(UUID projectId, String createdBy, String status, String search, int limit, long offset) {
        return runs.recent(projectId, createdBy, status, search, limit, offset);
    }

    /** A missing Run propagates to LabErrorHandlerAdapter.lab as HTTP 404. */
    @Override
    public LabRunEntity findRun(UUID runId) { return runs.get(runId); }

    /** A missing Gate propagates to LabErrorHandlerAdapter.lab as HTTP 404. */
    @Override
    public Gate findGate(UUID gateId) { return gates.get(gateId); }

    @Override
    public List<Gate> findRunGates(UUID runId) {
        runs.get(runId);
        return gates.list(runId);
    }

    /** A missing Gate returns HTTP 404. Database failures propagate as HTTP 500. */
    @Override
    public List<Message> findGateComments(UUID gateId) {
        gates.get(gateId);
        return gates.messages(gateId);
    }

    /** A missing review propagates to LabErrorHandlerAdapter.lab as HTTP 404. */
    @Override
    public GateReview findGateReview(UUID gateId) { return reviews.view(gateId); }

    /**
     * No assignment becomes HTTP 409. Routing maps an unreachable owner or remote HTTP 5xx to HTTP 503.
     * Remote HTTP 4xx is retained. Local filesystem exceptions propagate to LabErrorHandlerAdapter or default HTTP 500 handling.
     */
    @Override
    public FileView findRunFile(UUID id, String path) throws IOException {
        if (runs.get(id).workerId() == null) throw LabException.conflict("Run has no workspace owner");
        var owner = registry.binding(id);
        return registry.isReady() && owner.assignment().workerId().equals(registry.self().id())
                ? receiveRead(id, owner.assignment(), path) : routing.read(id, owner, path);
    }

    /** Stale assignments become HTTP 409. File errors propagate without changing Run state. */
    @Override
    public FileView receiveRead(UUID id, Assignment expected, String path) throws IOException {
        LabRunEntity run = runs.get(id);
        if (!registry.local(id, expected) || !runs.matches(run, expected)) throw LabException.conflict("Stale worker assignment");
        var file = workspace.read(run, path);
        trace.record(id, "OWNER_FILE_READ", file.path());
        return file;
    }
}

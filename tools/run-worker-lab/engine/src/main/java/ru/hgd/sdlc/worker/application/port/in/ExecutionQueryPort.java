package ru.hgd.sdlc.worker.application.port.in;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;

public interface ExecutionQueryPort {
    List<LabRunEntity> listRuns(UUID projectId, String createdBy, String status, String search, int limit, long offset);
    LabRunEntity findRun(UUID runId);
    Gate findGate(UUID gateId);
    List<Gate> findRunGates(UUID runId);
    List<Message> findGateComments(UUID gateId);
    GateReview findGateReview(UUID gateId);
    FileView findRunFile(UUID runId, String path) throws IOException;
    FileView receiveRead(UUID runId, Assignment expected, String path) throws IOException;
}

package ru.hgd.sdlc.worker.application.port.in;

import java.util.UUID;
import ru.hgd.sdlc.worker.application.result.GateReviewDecisionResult;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Submission;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;

public interface ExecutionCommandPort {
    RunActionResult createRun(CreateRunCommand command, String actor, UUID key);
    void dispatchStartRun(UUID runId);
    LabRunEntity stop(UUID runId, String actor);
    LabRunEntity recover(UUID runId, String actor);
    LabRunEntity retry(UUID runId, String actor);
    LabRunEntity retryPublish(UUID runId, String actor);
    RunActionResult decide(UUID gateId, String actor, UUID key, Submission submission);
    Message comment(UUID gateId, String actor, UUID key, String text);
    GateReview startReview(UUID gateId, String actor, UUID key, GateReview.Start start);
    GateReviewDecisionResult vote(UUID gateId, String actor, UUID key, GateReview.Verdict verdict);
    void requestWake(UUID runId);
    void receiveWake(UUID runId, Assignment expected);
}

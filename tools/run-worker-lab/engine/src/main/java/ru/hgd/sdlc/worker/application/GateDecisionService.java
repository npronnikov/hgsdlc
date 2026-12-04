package ru.hgd.sdlc.worker.application;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.application.result.GateReviewDecisionResult;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateReview.Start;
import ru.hgd.sdlc.worker.domain.GateReview.Verdict;
import ru.hgd.sdlc.worker.domain.GateReview.Vote;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Submission;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.TextValidator;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;
import ru.hgd.sdlc.worker.application.port.out.GateReviewRepositoryPort;
import ru.hgd.sdlc.worker.application.port.out.RequestReceiptStorePort;
import ru.hgd.sdlc.worker.application.port.out.RunEventPort;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;

/**
 * Failed command transactions roll back the decision, receipt, input, vote and audit writes together.
 * LabException propagates to LabErrorHandlerAdapter with its HTTP status. Unhandled database failures reach HTTP 500.
 */
@Service
public class GateDecisionService {

    private final RunRepositoryPort runs;
    private final RunEventPort events;
    private final GateRepositoryPort gates;
    private final GateReviewRepositoryPort reviews;
    private final RequestReceiptStorePort receipts;
    private final GateSubmissionValidator submissionValidator;
    private final TextValidator textValidator;

    public GateDecisionService(RunRepositoryPort runs, RunEventPort events, GateRepositoryPort gates, GateReviewRepositoryPort reviews,
                               RequestReceiptStorePort receipts,
                               GateSubmissionValidator submissionValidator, TextValidator textValidator) {
        this.runs = runs;
        this.events = events;
        this.gates = gates;
        this.reviews = reviews;
        this.receipts = receipts;
        this.submissionValidator = submissionValidator;
        this.textValidator = textValidator;
    }

    /** Invalid input, missing Gate or a stale version rolls back and propagates as HTTP 400/404/409. */
    @Transactional
    public RunActionResult decide(UUID gateId, String actor, UUID key, Submission submission) {
        if (key == null) return decideLocked(gateId, actor, submission);
        return receipts.once(actor, key, "gate:" + gateId, submission, RunActionResult.class,
                () -> decideLocked(gateId, actor, submission));
    }

    private RunActionResult decideLocked(UUID gateId, String actor, Submission submission) {
        LabRunEntity run = runs.lock(gates.get(gateId).runId());
        Gate gate = gates.lock(gateId);
        submissionValidator.validate(run, gate, submission);
        return accept(run, gate, actor, submission.decision(), submission.text(), submission.reviewCommentsIncluded());
    }

    /** Invalid text or a closed/full discussion rolls back and propagates as HTTP 400/404/409. */
    @Transactional
    public Message comment(UUID gateId, String actor, UUID key, String text) {
        textValidator.requireNonBlankUtf8(text);
        return receipts.once(actor, key, "comment:" + gateId, text, Message.class, () -> {
            LabRunEntity run = runs.lock(gates.get(gateId).runId());
            Gate gate = gates.lock(gateId);
            requireCurrent(run, gate);
            if (!gate.status().equals("OPEN") && !gate.status().equals("REVIEW") && !gate.status().equals("FINAL_DECISION")) {
                throw LabException.conflict("Gate changed");
            }
            if (gates.messageCount(gateId) >= 32) {
                throw LabException.conflict("Lab Gate discussion is full");
            }
            UUID id = UUID.randomUUID();
            gates.addMessage(gateId, id, actor, text);
            events.append(run.id(), "GATE_COMMENTED", id.toString());
            return new Message(id, actor, text);
        });
    }

    /** Missing/stale approval Gate rolls back the review opening and propagates as HTTP 404/409. */
    @Transactional
    public GateReview startReview(UUID gateId, String actor, UUID key, Start start) {
        if (start.initialVerdict() != Decision.APPROVE && start.initialVerdict() != Decision.REWORK) {
            throw new LabException(400, "Initial verdict must be APPROVE or REWORK");
        }
        if (start.initialVerdict() == Decision.REWORK) textValidator.requireNonBlankUtf8(start.instruction());
        return receipts.once(actor, key, "review-start:" + gateId, start, GateReview.class, () -> {
            LabRunEntity run = runs.lock(gates.get(gateId).runId());
            Gate gate = gates.lock(gateId);
            requireCurrent(run, gate);
            if (gate.kind() != Kind.HUMAN_APPROVAL || !gate.status().equals("OPEN") || start.gateVersion() != gate.version()) {
                throw LabException.conflict("Approval Gate changed");
            }
            reviews.open(UUID.randomUUID(), gateId, start);
            events.append(run.id(), "REVIEW_OPENED", gateId.toString());
            return reviews.get(gateId, false);
        });
    }

    /** Invalid or stale votes roll back together with any final decision and propagate as HTTP 400/404/409. */
    @Transactional
    public GateReviewDecisionResult vote(UUID gateId, String actor, UUID key, Verdict verdict) {
        return receipts.once(actor, key, "review-vote:" + gateId, verdict, GateReviewDecisionResult.class, () -> {
            LabRunEntity run = runs.lock(gates.get(gateId).runId());
            Gate gate = gates.lock(gateId);
            requireCurrent(run, gate);
            if (!gate.status().equals("REVIEW")) throw LabException.conflict("Gate is not in review");
            GateReview review = reviews.get(gateId, true);
            review.validate(verdict, textValidator);
            reviews.vote(review.id(), new Vote(verdict.role(), actor, verdict.decision(), verdict.reason()));
            events.append(run.id(), "REVIEW_VOTE", verdict.role().name());
            GateReview updated = reviews.get(gateId, false);
            if (!updated.complete()) return new GateReviewDecisionResult(updated, null);
            boolean matched = updated.matchesInitialVerdict();
            reviews.finish(review.id(), matched);
            if (!matched) {
                gates.close(gateId, "FINAL_DECISION");
                events.append(run.id(), "REVIEW_RETURNED_TO_ASSIGNEE", gateId.toString());
                return new GateReviewDecisionResult(reviews.get(gateId, false), null);
            }
            String instruction = updated.instruction();
            if (updated.initialVerdict() == null) {
                // Cycles opened before the migration contain only the reviewers' instructions.
                StringBuilder reasons = new StringBuilder();
                updated.votes().stream().filter(vote -> vote.decision() == Decision.REWORK)
                        .forEach(vote -> reasons.append(vote.role()).append(": ").append(vote.reason()).append('\n'));
                instruction = reasons.toString();
            }
            RunActionResult accepted = accept(run, gate, actor, updated.outcome(), instruction, updated.reviewCommentsIncluded());
            return new GateReviewDecisionResult(reviews.get(gateId, false), accepted);
        });
    }

    private RunActionResult accept(LabRunEntity run, Gate gate, String actor, Decision decision, String text,
                                   boolean reviewCommentsIncluded) {
        if (decision == Decision.REWORK && !reviewCommentsIncluded) {
            StringBuilder context = new StringBuilder(text);
            for (Message message : gates.messages(gate.id())) {
                context.append('\n').append(message.actor()).append(": ").append(message.body());
            }
            text = context.toString();
        }
        if (decision != Decision.APPROVE) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            gates.storeInput(gate.id(), bytes, GateSubmissionValidator.digest(bytes));
        }
        gates.accept(gate.id(), decision);
        runs.enqueueGate(run.id());
        events.append(run.id(), "GATE_ACCEPTED", gate.id() + " " + decision + " " + actor);
        return new RunActionResult(run.id(), LabRunEntity.Status.QUEUED, gate.id(), gate.version() + 1);
    }

    private void requireCurrent(LabRunEntity run, Gate gate) {
        if (run.status() != LabRunEntity.Status.WAITING_GATE || !gate.id().equals(run.gateId())) {
            throw LabException.conflict("Gate changed");
        }
    }

}

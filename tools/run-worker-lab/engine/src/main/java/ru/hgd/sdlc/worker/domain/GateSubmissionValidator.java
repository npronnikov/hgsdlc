package ru.hgd.sdlc.worker.domain;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public final class GateSubmissionValidator {
    public enum Kind { CLARIFICATION, HUMAN_INPUT, HUMAN_APPROVAL }
    public enum Decision { ANSWER, SUBMIT_INPUT, APPROVE, REWORK }

    public record Gate(UUID id, UUID runId, UUID executionId, Kind kind, long version,
                       String status, String prompt, Decision decision, long discussionVersion) {}
    public record Submission(long version, Long discussionVersion, Decision decision, String text,
                             boolean reviewCommentsIncluded, String comment) {}

    private final TextValidator textValidator;

    public GateSubmissionValidator(TextValidator textValidator) {
        this.textValidator = textValidator;
    }

    public void validate(LabRunEntity run, Gate gate, Submission submission) {
        boolean open = gate.status().equals("OPEN") || gate.status().equals("FINAL_DECISION");
        if (run.status() != LabRunEntity.Status.WAITING_GATE || !gate.id().equals(run.gateId())
                || !open || submission.version() != gate.version()) {
            throw LabException.conflict("Gate changed");
        }
        if (submission.decision() == null) {
            throw new LabException(400, "Decision is required");
        }
        boolean valid = switch (gate.kind()) {
            case CLARIFICATION -> submission.decision() == Decision.ANSWER;
            case HUMAN_INPUT -> submission.decision() == Decision.SUBMIT_INPUT;
            case HUMAN_APPROVAL -> submission.decision() == Decision.APPROVE || submission.decision() == Decision.REWORK;
        };
        if (!valid) {
            throw new LabException(400, "Decision does not match Gate kind");
        }
        if (submission.decision() == Decision.REWORK && submission.discussionVersion() != null
                && submission.discussionVersion() != gate.discussionVersion()) {
            throw LabException.conflict("Discussion changed");
        }
        if (submission.decision() != Decision.APPROVE) {
            textValidator.requireNonBlankUtf8(submission.text());
        }
    }

    public static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}

package ru.hgd.sdlc.worker.domain;

import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;

public record GateReview(UUID id, Gate gate, long version, String state, Decision initialVerdict,
                         String comment, String instruction, boolean reviewCommentsIncluded, List<Vote> votes) {
    public enum Role { OWNER, QA }
    public record Vote(Role role, String actor, Decision decision, String reason) {}
    public record Start(long gateVersion, Decision initialVerdict, String comment, String instruction,
                        boolean reviewCommentsIncluded) {}
    public record Verdict(long version, Role role, Decision decision, String reason) {}

    public void validate(Verdict verdict, TextValidator textValidator) {
        if (!state.equals("OPEN") || version != verdict.version()) {
            throw LabException.conflict("Review cycle changed");
        }
        if (verdict.role() == null || (verdict.decision() != Decision.APPROVE && verdict.decision() != Decision.REWORK)) {
            throw new LabException(400, "Review requires a role and APPROVE or REWORK");
        }
        if (votes.stream().anyMatch(vote -> vote.role() == verdict.role())) {
            throw LabException.conflict("Role already voted");
        }
        if (verdict.decision() == Decision.REWORK || (verdict.reason() != null && !verdict.reason().isBlank())) {
            textValidator.requireNonBlankUtf8(verdict.reason());
        }
    }

    public boolean complete() { return votes.size() == Role.values().length; }

    public boolean matchesInitialVerdict() {
        return initialVerdict == null || votes.stream().allMatch(vote -> vote.decision() == initialVerdict);
    }

    public Decision outcome() {
        if (initialVerdict != null) return initialVerdict;
        return votes.stream().anyMatch(vote -> vote.decision() == Decision.REWORK) ? Decision.REWORK : Decision.APPROVE;
    }
}

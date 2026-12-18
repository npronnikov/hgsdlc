package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

/** Gate eligibility derived from the durable benchmark case, without exposing a Run entity. */
public interface BenchmarkGatePolicy {
    record Candidate(UUID runId, boolean benchmark) {}

    boolean isSystemDecision(Candidate run, User actor);
    boolean isManualAllowed(UUID runId);
    boolean isAssistanceRequired(UUID runId);
    boolean isClarificationAllowed(Candidate run, UUID gateId, User actor);
    void enforceHumanDecisionAllowed(Candidate run, User actor);
    void enforceHumanInputAllowed(Candidate run, User actor);
}

package ru.hgd.sdlc.application.benchmark.command;

import java.util.UUID;

public record SubmitBenchmarkVerdictCommand(
        UUID benchmarkRunId,
        String verdict,
        String actorUsername,
        String reviewComment,
        String lineCommentsJson,
        String decisionScoresJson
) {
}

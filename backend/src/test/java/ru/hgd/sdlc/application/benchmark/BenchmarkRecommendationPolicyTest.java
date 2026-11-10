package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BenchmarkRecommendationPolicyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REFERENCE = "reference@1";
    private static final String CHALLENGER = "challenger@2";

    @Test
    void failedChallengerCannotBeRecommendedDespiteHigherScores() {
        var choice = BenchmarkReportService.recommend(List.of(evaluation("PASS", 90, "FAIL", 100)),
                REFERENCE, CHALLENGER, 1);

        assertEquals(REFERENCE, choice.flow());
    }

    @Test
    void challengerThatPassesWhileReferenceFailsIsRecommended() {
        var choice = BenchmarkReportService.recommend(List.of(evaluation("FAIL", 100, "PASS", 90)),
                REFERENCE, CHALLENGER, 1);

        assertEquals(CHALLENGER, choice.flow());
    }

    @Test
    void neitherFlowIsRecommendedWhenBothFailOrCoverageIsIncomplete() {
        assertNull(BenchmarkReportService.recommend(List.of(evaluation("FAIL", 90, "FAIL", 100)),
                REFERENCE, CHALLENGER, 1).flow());
        assertNull(BenchmarkReportService.recommend(List.of(evaluation("PASS", 90, "PASS", 100)),
                REFERENCE, CHALLENGER, 2).flow());
    }

    @Test
    void scoresChooseLeaderOnlyWhenBothFlowsPassAllCases() {
        assertEquals(CHALLENGER, BenchmarkReportService.recommend(
                List.of(evaluation("PASS", 90, "PASS", 100)), REFERENCE, CHALLENGER, 1).flow());
        assertNull(BenchmarkReportService.recommend(
                List.of(evaluation("PASS", 90, "PASS", 90)), REFERENCE, CHALLENGER, 1).flow());
    }

    private static BenchmarkReportService.Evaluation evaluation(String referenceVerdict, int referenceScore,
                                                                 String challengerVerdict, int challengerScore) {
        return new BenchmarkReportService.Evaluation(UUID.randomUUID(), UUID.randomUUID(), 1, "VALID", "schema",
                score(referenceVerdict, referenceScore), score(challengerVerdict, challengerScore),
                List.of(), java.time.Instant.now());
    }

    private static JsonNode score(String verdict, int total) {
        var result = JSON.createObjectNode();
        result.put("verdict", verdict);
        result.put("completeness", total);
        result.put("correctness", total);
        result.put("test_coverage", total);
        result.put("critical_vulnerabilities", 0);
        result.put("critical_errors", 0);
        return result;
    }
}

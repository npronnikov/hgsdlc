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
        var choice = BenchmarkReportPublication.recommend(List.of(evaluation("FAIL", 70, 100)),
                REFERENCE, CHALLENGER, 1);

        assertEquals(REFERENCE, choice.flow());
    }

    @Test
    void improvedPassingChallengerIsRecommended() {
        var choice = BenchmarkReportPublication.recommend(List.of(evaluation("PASS", 70, 80)),
                REFERENCE, CHALLENGER, 1);

        assertEquals(CHALLENGER, choice.flow());
    }

    @Test
    void incompleteCoverageCannotRecommendCandidate() {
        assertNull(BenchmarkReportPublication.recommend(List.of(evaluation("PASS", 70, 80)),
                REFERENCE, CHALLENGER, 2).flow());
    }

    @Test
    void parityWithMeasuredReferenceIsNotAnImprovement() {
        assertNull(BenchmarkReportPublication.recommend(
                List.of(evaluation("PASS", 70, 70)), REFERENCE, CHALLENGER, 1).flow());
    }

    private static BenchmarkReportQueries.Evaluation evaluation(String challengerVerdict,
                                                                 int referenceScore, int challengerScore) {
        return new BenchmarkReportQueries.Evaluation(UUID.randomUUID(), UUID.randomUUID(), 1, "VALID", "schema",
                score(referenceScore), score(challengerVerdict, challengerScore),
                List.of(), java.time.Instant.now());
    }

    private static JsonNode score(int points) {
        var result = JSON.createObjectNode();
        result.put("completeness", points);
        result.put("correctness", points);
        result.put("test_coverage", points);
        result.put("critical_vulnerabilities", 0);
        result.put("critical_errors", 0);
        return result;
    }

    private static JsonNode score(String verdict, int points) {
        var result = score(points).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) result).put("verdict", verdict);
        return result;
    }
}

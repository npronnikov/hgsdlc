package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkJudgeComparativeValidationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BenchmarkJudgeService judge = new BenchmarkJudgeService(null, json, null, null, null, null, null, null, null);

    @Test
    void identicalResultsPassEvenWhenAbsoluteScoresAreBelowFormerThresholds() throws Exception {
        var result = json.readTree("""
                {"reference":{"completeness":70,"correctness":75,"test_coverage":30,
                  "critical_vulnerabilities":1,"critical_errors":0},
                 "challenger":{"completeness":70,"correctness":75,"test_coverage":30,
                  "critical_vulnerabilities":1,"critical_errors":0,
                  "verdict":"PASS","summary":"Same outcome","findings":[]}}
                """);

        assertTrue(judge.validate(BenchmarkJudgeDefaults.CORE_SCHEMA, result).isEmpty());
    }

    @Test
    void candidateRegressionCannotReceivePass() throws Exception {
        var result = json.readTree("""
                {"reference":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0},
                 "challenger":{"completeness":89,"correctness":95,"test_coverage":90,
                  "critical_vulnerabilities":0,"critical_errors":0,
                  "verdict":"PASS","summary":"Regression","findings":[]}}
                """);

        assertTrue(judge.validate(BenchmarkJudgeDefaults.CORE_SCHEMA, result).stream()
                .anyMatch(error -> error.contains("candidate PASS violates comparison criteria")));
    }

    @Test
    void referenceVerdictAndSeparateCandidateObjectAreRejected() throws Exception {
        var referenceVerdict = json.readTree("""
                {"reference":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0,"verdict":"PASS"},
                 "challenger":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0,
                  "verdict":"PASS","summary":"Same","findings":[]}}
                """);
        var candidateOnly = referenceVerdict.path("challenger");

        assertFalse(judge.validate(BenchmarkJudgeDefaults.CORE_SCHEMA, referenceVerdict).isEmpty());
        assertFalse(judge.validate(BenchmarkJudgeDefaults.CORE_SCHEMA, candidateOnly).isEmpty());
    }

    @Test
    void failureWithoutFindingIsInvalid() throws Exception {
        var result = json.readTree("""
                {"reference":{"completeness":70,"correctness":75,"test_coverage":30,
                  "critical_vulnerabilities":0,"critical_errors":0},
                 "challenger":{"completeness":70,"correctness":75,"test_coverage":30,
                  "critical_vulnerabilities":0,"critical_errors":0,
                  "verdict":"FAIL","summary":"Same outcome","findings":[]}}
                """);

        assertTrue(judge.validate(BenchmarkJudgeDefaults.CORE_SCHEMA, result).stream()
                .anyMatch(error -> error.contains("candidate FAIL requires a specific finding")));
    }
}

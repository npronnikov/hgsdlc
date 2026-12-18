package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BenchmarkDefinitionServiceTest {
    @Test
    void legacyDefinitionWithoutCandidateModelRemainsReadable() throws Exception {
        var config = new ObjectMapper().readValue("""
                {"challengerFlow":"challenger@1","judgeModel":"judge","env":{},"externalGateBindings":{}}
                """, BenchmarkRunService.DraftRequest.class);
        assertNull(config.runModel());
        assertEquals("judge", config.judgeModel());
    }
}

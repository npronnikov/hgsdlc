package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import static org.junit.jupiter.api.Assertions.assertEquals;

// The frontend derives AssistantScreen.Benchmark for every /benchmark* route; the backend
// enum must recognize it or the whole benchmark v2 surface silently collapses to UNKNOWN.
class BenchmarkScreenTest {
    @Test
    void recognizesTheBenchmarkRouteScreenFromTheFrontend() {
        assertEquals("BENCHMARK", AssistantScreen.fromString("BENCHMARK").toString());
    }
}

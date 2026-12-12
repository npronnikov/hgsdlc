package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AnalyticsScreenTest {
    @Test
    void recognizesTheAnalyticsRouteScreenFromTheFrontend() {
        assertEquals("ANALYTICS", AssistantScreen.fromString("ANALYTICS").toString());
    }
}

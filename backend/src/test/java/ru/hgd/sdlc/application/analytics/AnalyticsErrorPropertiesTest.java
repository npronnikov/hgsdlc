package ru.hgd.sdlc.application.analytics;

import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class AnalyticsErrorPropertiesTest {
    @Test
    void normalizesConfiguredCodes() {
        var properties = new AnalyticsErrorProperties();
        properties.setHumanErrorCodes(Set.of(" checkout_failed ", ""));
        properties.setApplicationErrorCodes(Set.of("runtime_crashed"));
        properties.validate();
        assertThat(properties.getHumanErrorCodes()).containsExactly("CHECKOUT_FAILED");
        assertThat(properties.getApplicationErrorCodes()).containsExactly("RUNTIME_CRASHED");
    }

    @Test
    void rejectsOverlappingCategoriesToPreventDoubleCounting() {
        var properties = new AnalyticsErrorProperties();
        properties.setHumanErrorCodes(Set.of(" checkout_failed "));
        properties.setApplicationErrorCodes(Set.of("CHECKOUT_FAILED"));
        assertThatThrownBy(properties::validate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CHECKOUT_FAILED");
    }
}

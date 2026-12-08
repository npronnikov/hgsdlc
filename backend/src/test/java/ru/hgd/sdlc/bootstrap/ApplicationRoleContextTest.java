package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApplicationRoleContextTest {
    @Test
    void unknownRoleFailsBeforeTheApplicationStarts() {
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class)
                    .profiles("test")
                    .run("--server.port=0", "--hgsdlc.application.role=unknown")) {
                // Close the context if role validation failed to stop startup.
            }
        }).hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasStackTraceContaining("hgsdlc.application.role")
                .hasStackTraceContaining("standalone, api, worker");
    }
}

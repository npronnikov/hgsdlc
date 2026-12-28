package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Выход потока помнит последнюю строку: терминальная строка с ошибкой хода остаётся в запросе журнала. */
class ActivityStreamOutcomeTest {

    // порция записывается с ненулевым смещением в общем буфере чтения и без перевода строки в конце
    @Test
    void aChunkWrittenWithAnOffsetKeepsItsOwnBytes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] error = "{\"type\":\"error\",\"code\":\"AGENT_FAILED\",\"message\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
        byte[] buffer = new byte[error.length + 5];
        buffer[0] = '{';
        buffer[1] = '"';
        System.arraycopy(error, 0, buffer, 5, error.length);

        try (var tracked = new ActivityStreamOutcome.TrackedOutput(out, request)) {
            tracked.write(buffer, 5, error.length);
            tracked.write('\n');
        }

        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo(new String(error, StandardCharsets.UTF_8) + "\n");
        assertThat(ActivityStreamOutcome.failure(request))
                .isEqualTo(new ActivityStreamOutcome.Error("AGENT_FAILED", "boom"));
    }
}

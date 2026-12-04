package ru.hgd.sdlc.worker.domain;

import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

@Component
public final class TextValidator {
    private static final int MAX_TEXT_BYTES = 65_536;

    public void requireNonBlankUtf8(String text) {
        if (text == null || text.isBlank() || text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
            throw new LabException(400, "Expected nonblank UTF-8 text of at most " + MAX_TEXT_BYTES + " bytes");
        }
    }
}

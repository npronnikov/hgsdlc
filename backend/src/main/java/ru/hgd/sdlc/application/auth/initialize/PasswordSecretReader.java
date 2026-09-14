package ru.hgd.sdlc.application.auth.initialize;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
public class PasswordSecretReader {
    public String read(Path path) {
        if (path == null) {
            throw new IllegalStateException("INITIAL_ADMIN_PASSWORD_FILE is required");
        }
        try {
            String value = Files.readString(path, StandardCharsets.UTF_8);
            if (value.endsWith("\r\n")) {
                value = value.substring(0, value.length() - 2);
            } else if (value.endsWith("\n")) {
                value = value.substring(0, value.length() - 1);
            }
            if (value.isEmpty()) {
                throw new IllegalStateException("Initial admin password secret is empty");
            }
            return value;
        } catch (IOException error) {
            throw new IllegalStateException("Initial admin password secret is unavailable", error);
        }
    }
}

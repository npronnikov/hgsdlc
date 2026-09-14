package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PasswordSecretReaderTest {
    @TempDir
    Path tempDir;

    private final PasswordSecretReader reader = new PasswordSecretReader();

    @Test
    void readsUtf8SecretAndRemovesOneLineEnding() throws Exception {
        Path file = tempDir.resolve("password");
        Files.writeString(file, "customer-secret\r\n");

        assertEquals("customer-secret", reader.read(file));
    }

    @Test
    void preservesIntentionalSpaces() throws Exception {
        Path file = tempDir.resolve("password");
        Files.writeString(file, " customer-secret ");

        assertEquals(" customer-secret ", reader.read(file));
    }

    @Test
    void rejectsMissingFileWithoutDisclosingPath() {
        Path missing = tempDir.resolve("sensitive-name");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> reader.read(missing));

        assertFalse(error.getMessage().contains("sensitive-name"));
        assertNull(error.getCause());
    }

    @Test
    void rejectsEmptyFile() throws Exception {
        Path empty = tempDir.resolve("empty");
        Files.writeString(empty, "\n");

        assertThrows(IllegalStateException.class, () -> reader.read(empty));
    }

    @Test
    void rejectsOversizedSecretFile() throws Exception {
        Path oversized = tempDir.resolve("oversized");
        Files.writeString(oversized, "x".repeat(4097));

        IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> reader.read(oversized)
        );

        assertEquals("Initial admin password secret is too large", error.getMessage());
    }
}

package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

// Writes the captured agent stderr tail into the per-attempt agent.stderr.log slot
// (materialized by CodingAgentPort, served by NodeLogService when non-empty).
final class AcpStderrLogWriter {
    private static final Logger log = LoggerFactory.getLogger(AcpStderrLogWriter.class);

    private AcpStderrLogWriter() {}

    static void write(Path path, String stderr) {
        write(path, stderr, false);
    }

    static void write(Path path, String stderr, boolean append) {
        if (path == null || stderr == null || stderr.isBlank()) {
            return;
        }
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, stderr + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) {
            // a diagnostics file must never fail the turn itself
            log.warn("failed to write agent stderr log {}: {}", path, ex.getMessage());
        }
    }
}

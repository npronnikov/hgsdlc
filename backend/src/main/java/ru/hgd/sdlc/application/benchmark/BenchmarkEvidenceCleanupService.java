package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkEvidenceCleanupService implements BenchmarkLocalEvidenceCleanup {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkEvidenceCleanupService.class);
    private final SettingsService settings;

    @Override
    public void deleteEvidence(UUID runId) {
        try {
            deleteTree(runId);
        } catch (IOException | RuntimeException ex) {
            log.warn("benchmark_evidence_cleanup_failed run_id={}", runId, ex);
        }
    }

    void deleteTree(UUID runId) throws IOException {
        Path root = Path.of(settings.getWorkspaceRoot()).toAbsolutePath().normalize()
                .resolve("benchmark-evidence").resolve(runId.toString());
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (!directory.toFile().setWritable(true, true)) {
                    throw new IOException("Could not make benchmark evidence directory writable: " + directory);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}

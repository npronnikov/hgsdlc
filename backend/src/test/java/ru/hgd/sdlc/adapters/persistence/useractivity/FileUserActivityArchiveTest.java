package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FileUserActivityArchiveTest {

    @TempDir
    Path directory;

    @Test
    void archiveIsWrittenInTheEventContractWithAChecksumFile() throws Exception {
        UserActivityEventEntity first = event("alice");
        UserActivityEventEntity second = event("bob");

        UserActivityArchivePort.ArchiveResult result = new FileUserActivityArchive(directory).archive(List.of(first, second));

        Path body = directory.resolve("user-activity-" + result.batchId() + ".ndjson");
        List<String> lines = Files.readAllLines(body, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(2);
        // каждая строка читается тем же контрактом, что пишется в базу и в Kafka
        assertThat(UserActivityEventJson.read(lines.get(0))).isEqualTo(UserActivityEventMapper.toContract(first));
        assertThat(UserActivityEventJson.read(lines.get(1))).isEqualTo(UserActivityEventMapper.toContract(second));
        assertThat(result.records()).isEqualTo(2);
        assertThat(result.bytes()).isEqualTo(Files.size(body));

        String checksumLine = Files.readString(directory.resolve("user-activity-" + result.batchId() + ".sha256"));
        assertThat(checksumLine).startsWith(result.checksum() + "  user-activity-" + result.batchId() + ".ndjson");
        assertThat(result.checksum()).hasSize(64);
    }

    @Test
    void emptyBatchIsNotWritten() {
        UserActivityArchivePort.ArchiveResult result = new FileUserActivityArchive(directory).archive(List.of());

        assertThat(result.records()).isZero();
        try (var files = Files.list(directory)) {
            assertThat(files).isEmpty();
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static UserActivityEventEntity event(String userId) {
        return UserActivityEventEntity.builder().id(UUID.randomUUID()).userId(userId).usernameSnapshot(userId)
                .eventType(UserActivityType.USER_MUTATION).action("projects.update").occurredAt(Instant.parse("2026-12-01T10:00:00Z"))
                .result(ActivityResult.SUCCESS).build();
    }
}

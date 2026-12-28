package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Пакет архива: записи читаются контрактом событий, опись — сумма SHA-256 содержимого в формате sha256sum. */
class FileUserActivityArchiveTest {

    private static final String PREFIX = "user-activity-";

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

        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(body)));
        assertThat(result.checksum()).isEqualTo(checksum).hasSize(64);
        assertThat(Files.readString(directory.resolve("user-activity-" + result.batchId() + ".sha256")))
                .isEqualTo(checksum + "  user-activity-" + result.batchId() + ".ndjson\n");
    }

    @Test
    void emptyBatchIsNotWritten() {
        UserActivityArchivePort.ArchiveResult result = new FileUserActivityArchive(directory).archive(List.of());

        assertThat(result.records()).isZero();
        assertThat(result.batchId()).isNull();
        try (var files = Files.list(directory)) {
            assertThat(files).isEmpty();
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // каталог, занятый обычным файлом, архивом не работает; временный каталог — работает, и пробный
    // файл проверки удаляется
    @Test
    void unavailableReasonNamesWhyTheDirectoryCannotTakeAPackage() throws Exception {
        assertThat(UserActivityArchivePort.unavailable(null)).contains("not_configured");
        Path occupied = directory.resolve("occupied");
        Files.writeString(occupied, "not a directory");
        assertThat(new FileUserActivityArchive(occupied).unavailabilityReason()).contains("not_a_directory");

        Path working = directory.resolve("archive");
        FileUserActivityArchive archive = new FileUserActivityArchive(working);

        assertThat(archive.unavailabilityReason()).isEmpty();
        assertThat(UserActivityArchivePort.unavailable(archive)).isEmpty();
        assertThat(working).isDirectory();
        try (var created = Files.list(working)) {
            assertThat(created).isEmpty();
        }
        // после проверки пакет пишется в тот же каталог
        assertThat(archive.archive(List.of(event("alice"))).records()).isEqualTo(1);
    }

    private static UserActivityEventEntity event(String userId) {
        return UserActivityEventEntity.builder().id(UUID.randomUUID()).userId(userId).usernameSnapshot(userId)
                .eventType(UserActivityType.USER_MUTATION).action("projects.update").occurredAt(Instant.parse("2026-12-01T10:00:00Z"))
                .result(ActivityResult.SUCCESS).build();
    }
}

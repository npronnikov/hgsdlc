package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Архив журнала файлами в каталоге: один пакет — один файл в формате контракта событий
 * (JSON, по событию на строку) и рядом файл с контрольной суммой. Пакет читается тем же
 * контрактом, что пишется в базу и в Kafka, — восстановление не зависит от схемы таблицы.
 */
public class FileUserActivityArchive implements UserActivityArchivePort {

    private static final String PREFIX = "user-activity-";

    private final Path directory;

    public FileUserActivityArchive(Path directory) {
        this.directory = directory;
    }

    @Override
    public ArchiveResult archive(List<UserActivityEventEntity> events) {
        if (events == null || events.isEmpty()) {
            return new ArchiveResult(null, null, 0, 0);
        }
        StringBuilder body = new StringBuilder();
        for (UserActivityEventEntity event : events) {
            UserActivityEvent contract = UserActivityEventMapper.toContract(event);
            body.append(UserActivityEventJson.write(contract)).append('\n');
        }
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        String batchId = UUID.randomUUID().toString();
        String checksum = sha256(bytes);
        String fileName = PREFIX + batchId + ".ndjson";
        try {
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(fileName), body, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            Files.writeString(directory.resolve(PREFIX + batchId + ".sha256"), checksum + "  " + fileName + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            throw new UncheckedIOException("user activity archive write failed: " + directory, ex);
        }
        return new ArchiveResult(batchId, checksum, bytes.length, events.size());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}

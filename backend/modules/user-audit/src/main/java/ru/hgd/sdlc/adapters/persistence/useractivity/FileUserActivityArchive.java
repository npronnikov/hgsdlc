package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Архив журнала файлами в каталоге: один пакет — один файл (JSON, по записи на строку, контракт
 * события) и рядом опись в формате {@code sha256sum}: сумма, два пробела, имя файла.
 * <p>
 * Содержимое пакета доводится до носителя до возвращения из {@link #archive}: строки журнала
 * удаляются сразу за ним, и копия, оставшаяся только в страничном кэше, копией не считается.
 */
public class FileUserActivityArchive implements UserActivityArchivePort {

    private static final String PREFIX = "user-activity-";
    private static final String BODY_SUFFIX = ".ndjson";
    private static final String MANIFEST_SUFFIX = ".sha256";
    /** Пробный файл проверки каталога: скрытый, чтобы не смешиваться с пакетами и описями. */
    private static final String PROBE_PREFIX = ".probe-";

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
            body.append(UserActivityEventJson.write(UserActivityEventMapper.toContract(event))).append('\n');
        }
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        String batchId = UUID.randomUUID().toString();
        String checksum = sha256(bytes);
        String fileName = PREFIX + batchId + BODY_SUFFIX;
        try {
            Files.createDirectories(directory);
            writeDurable(directory.resolve(fileName), bytes);
            writeDurable(directory.resolve(PREFIX + batchId + MANIFEST_SUFFIX),
                    (checksum + "  " + fileName + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new UncheckedIOException("user activity archive write failed: " + directory, ex);
        }
        return new ArchiveResult(batchId, checksum, bytes.length, events.size());
    }

    /** Каталог создаётся при записи пакета, поэтому проверяется тем же: каталог есть или создаётся и принимает запись. */
    @Override
    public Optional<String> unavailabilityReason() {
        if (Files.exists(directory) && !Files.isDirectory(directory)) {
            return Optional.of("not_a_directory");
        }
        Path probe = directory.resolve(PROBE_PREFIX + UUID.randomUUID());
        try {
            Files.createDirectories(directory);
            writeDurable(probe, new byte[0]);
            Files.deleteIfExists(probe);
            return Optional.empty();
        } catch (IOException | SecurityException ex) {
            return Optional.of(Files.isDirectory(directory) ? "not_writable" : "not_created");
        }
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    /** Создаёт файл и доводит его содержимое до носителя: перезапись готового пакета исключена. */
    private static void writeDurable(Path path, byte[] content) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }
}

package ru.hgd.sdlc.application.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.regex.Pattern;

public final class TemporaryCatalogCheckout implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TemporaryCatalogCheckout.class);
    private static final Pattern OWNED_DIRECTORY = Pattern.compile("catalog-(\\d+)-(\\d+)-.+");
    private final Path directory;

    public TemporaryCatalogCheckout() throws IOException {
        Path root = root();
        try {
            if (Files.getFileStore(root.getParent()).supportsFileAttributeView("posix")) {
                Files.createDirectory(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectory(root);
            }
        } catch (FileAlreadyExistsException ignored) {
            // Other API processes using the same temporary disk share this parent only.
        }
        requirePrivateRoot(root);
        var current = ProcessHandle.current();
        long startMillis = current.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
        directory = Files.createTempDirectory(root, "catalog-" + current.pid() + "-" + startMillis + "-");
    }

    public Path path() {
        return directory.resolve("checkout");
    }

    static void cleanAbandoned() {
        Path root = root();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var directories = Files.newDirectoryStream(root)) {
            requirePrivateRoot(root);
            var owner = Files.getOwner(root, LinkOption.NOFOLLOW_LINKS);
            for (Path path : directories) {
                var match = OWNED_DIRECTORY.matcher(path.getFileName().toString());
                if (!match.matches() || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                        || !owner.equals(Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))) {
                    continue;
                }
                long pid = Long.parseLong(match.group(1));
                long started = Long.parseLong(match.group(2));
                if (started == 0) {
                    continue;
                }
                boolean abandoned = ProcessHandle.of(pid)
                        .map(process -> process.info().startInstant().map(instant -> instant.toEpochMilli() != started).orElse(false))
                        .orElse(true);
                if (abandoned) {
                    FileSystemUtils.deleteRecursively(path);
                }
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("Could not clean abandoned catalog checkouts ({})", failure.getClass().getSimpleName());
        }
    }

    private static void requirePrivateRoot(Path root) throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid catalog temporary directory");
        }
        var principal = root.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
        if (!Files.getOwner(root, LinkOption.NOFOLLOW_LINKS).equals(principal)) {
            throw new IOException("Catalog temporary directory belongs to another user");
        }
        if (Files.getFileStore(root).supportsFileAttributeView("posix")
                && !Files.getPosixFilePermissions(root, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("Catalog temporary directory is not private");
        }
    }

    private static Path root() {
        return Path.of(System.getProperty("java.io.tmpdir"), "hgsdlc-catalog-checkouts");
    }

    @Override
    public void close() {
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException failure) {
            log.warn("Could not remove temporary catalog checkout ({})", failure.getClass().getSimpleName());
        }
    }
}

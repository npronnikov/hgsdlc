package ru.hgd.sdlc.application.shared.port.out;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.CopyOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

public interface WorkspacePort {
    boolean exists(Path path);

    /** Resolves links, returning null when the path no longer exists. */
    Path realPathIfExists(Path path) throws IOException;

    boolean isDirectory(Path path);

    void createDirectories(Path path) throws IOException;

    void write(Path path, byte[] content) throws IOException;

    /** Same-filesystem replacement with both file contents and directory entry flushed. */
    void writeAtomically(Path path, byte[] content) throws IOException;

    /** Flushes a temporary file beside the target so a group of writes can be prepared before any replacement. */
    PreparedAtomicWrite prepareAtomicWrite(Path path, byte[] content) throws IOException;

    /** Reads only a regular file beneath the trusted root and does not follow symlinks. */
    String checksumFileSecurely(Path trustedRoot, Path path) throws IOException;

    interface PreparedAtomicWrite extends AutoCloseable {
        void replace() throws IOException;

        @Override
        void close() throws IOException;
    }


    void writeString(Path path, String content, Charset charset, OpenOption... options) throws IOException;

    String readString(Path path, Charset charset) throws IOException;

    byte[] readAllBytes(Path path) throws IOException;

    long size(Path path) throws IOException;

    /** Stable across appends. Only a genuinely absent file returns an empty result. */
    Optional<LogFileInfo> inspectLogFile(Path path) throws IOException;

    record LogFileInfo(long size, String fileId) {}

    void copy(Path source, Path target, CopyOption... options) throws IOException;

    void deleteIfExists(Path path) throws IOException;

    List<Path> listRegularFilesRecursively(Path root) throws IOException;

    /** Immediate children (files and directories) of a directory, non-recursive. */
    List<Path> listDirectChildren(Path dir) throws IOException;

    List<Path> listDescendantsReverse(Path root) throws IOException;

    List<Path> glob(Path base, String pattern) throws IOException;

    ReadChunkResult readChunk(Path path, long offset, int maxBytes) throws IOException;

    /**
     * Reads a file descriptor-relative to a trusted directory without following symlinks in any path component.
     * Implementations must fail closed when their filesystem provider cannot offer race-safe directory traversal.
     */
    SecureReadResult readFileSecurely(Path trustedRoot, Path path, long maxBytes) throws IOException;

    /** The caller owns a verified, detached copy. Unsupported providers must not fall back to path-based reads. */
    default InputStream openVerifiedSnapshot(Path trustedRoot, Path path, long expectedSize, String sha256)
            throws IOException {
        throw new SecureFileAccessUnavailableException();
    }

    class FileVersionMismatchException extends IOException {
        public FileVersionMismatchException() {
            super("File no longer matches its published metadata");
        }
    }

    record ReadChunkResult(
            long normalizedOffset,
            long fileLength,
            byte[] data,
            int bytesRead
    ) {}

    record SecureReadResult(
            long size,
            byte[] content
    ) {}

    class SecureFileAccessUnavailableException extends IOException {
        public SecureFileAccessUnavailableException() {
            super("Secure file access is unavailable");
        }
    }
}

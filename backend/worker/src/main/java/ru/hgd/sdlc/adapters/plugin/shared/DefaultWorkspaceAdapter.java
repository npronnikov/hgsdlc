package ru.hgd.sdlc.adapters.plugin.shared;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class DefaultWorkspaceAdapter implements WorkspacePort {
    private static final int ENOENT = 2;
    private static final int EINTR = 4;
    private static final int FILE_TYPE_MASK = 0170000;
    private static final int REGULAR_FILE_TYPE = 0100000;
    private static final int READ_CHUNK_BYTES = 8192;

    @Override
    public boolean exists(Path path) {
        return path != null && Files.exists(path);
    }
    @Override
    public Path realPathIfExists(Path path) throws IOException {
        try {
            return path.toRealPath();
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    @Override
    public boolean isDirectory(Path path) {
        return path != null && Files.isDirectory(path);
    }
    @Override
    public void createDirectories(Path path) throws IOException {
        if (path != null) {
            Files.createDirectories(path);
        }
    }
    @Override
    public void write(Path path, byte[] content) throws IOException {
        Files.write(path, content);
    }
    @Override
    public void writeAtomically(Path path, byte[] content) throws IOException {
        try (var write = prepareAtomicWrite(path, content)) {
            write.replace();
        }
    }

    @Override
    public PreparedAtomicWrite prepareAtomicWrite(Path path, byte[] content) throws IOException {
        Path target = path.toAbsolutePath().normalize();
        Path pending = Files.createTempFile(target.getParent(), ".hgsdlc-write-", ".pending");
        boolean prepared = false;
        try {
            try (var file = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                var bytes = ByteBuffer.wrap(content);
                while (bytes.hasRemaining()) {
                    file.write(bytes);
                }
                file.force(true);
            }
            prepared = true;
        } finally {
            if (!prepared) {
                Files.deleteIfExists(pending);
            }
        }
        return new PreparedReplacement(pending, target);
    }

    private record PreparedReplacement(Path pending, Path target) implements PreparedAtomicWrite {
        @Override
        public void replace() throws IOException {
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (var directory = FileChannel.open(target.getParent(), StandardOpenOption.READ)) {
                directory.force(true);
            }
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(pending);
        }
    }

    @Override
    public void writeString(Path path, String content, Charset charset, OpenOption... options) throws IOException {
        Files.writeString(path, content, charset, options);
    }
    @Override
    public String readString(Path path, Charset charset) throws IOException {
        return Files.readString(path, charset);
    }
    @Override
    public byte[] readAllBytes(Path path) throws IOException {
        return Files.readAllBytes(path);
    }
    @Override
    public Optional<LogFileInfo> inspectLogFile(Path path) throws IOException {
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        }
        if (!attrs.isRegularFile()) {
            throw new IOException("Log is not a regular file");
        }
        // Expose an opaque generation, keeping filesystem keys and paths on the Worker.
        String key = attrs.fileKey() + ":" + attrs.creationTime();
        return Optional.of(new LogFileInfo(attrs.size(),
                UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString()));
    }

    @Override
    public long size(Path path) throws IOException {
        return Files.size(path);
    }
    @Override
    public void copy(Path source, Path target, CopyOption... options) throws IOException {
        Files.copy(source, target, options);
    }
    @Override
    public void deleteIfExists(Path path) throws IOException {
        Files.deleteIfExists(path);
    }
    @Override
    public List<Path> listRegularFilesRecursively(Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).toList();
        }
    }
    @Override
    public List<Path> listDirectChildren(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var stream = Files.list(dir)) {
            return stream.toList();
        }
    }
    @Override
    public List<Path> listDescendantsReverse(Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            return stream.sorted(Comparator.reverseOrder()).filter((path) -> !path.equals(root)).toList();
        }
    }
    @Override
    public List<Path> glob(Path base, String pattern) throws IOException {
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        var matcher = LogicalPathUtil.compileGlob(pattern);
        try (var stream = Files.walk(base)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> matcher.test(base.relativize(p).toString()))
                    .toList();
        }
    }
    @Override
    public ReadChunkResult readChunk(Path path, long offset, int maxBytes) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long fileLength = raf.length();
            long normalizedOffset = Math.max(offset, 0L);
            if (normalizedOffset >= fileLength) {
                return new ReadChunkResult(normalizedOffset, fileLength, new byte[0], 0);
            }
            raf.seek(normalizedOffset);
            int chunkSize = (int) Math.min(fileLength - normalizedOffset, Math.max(maxBytes, 0));
            byte[] buffer = new byte[chunkSize];
            int read = raf.read(buffer);
            if (read <= 0) {
                return new ReadChunkResult(normalizedOffset, fileLength, new byte[0], 0);
            }
            return new ReadChunkResult(normalizedOffset, fileLength, buffer, read);
        }
    }

    @Override
    public SecureReadResult readFileSecurely(Path trustedRoot, Path path, long maxBytes) throws IOException {
        return readSecurely(trustedRoot, path, descriptor -> readNative(descriptor, maxBytes));
    }

    @Override
    public String checksumFileSecurely(Path trustedRoot, Path path) throws IOException {
        return readSecurely(trustedRoot, path, this::checksumNative);
    }

    @Override
    public InputStream openVerifiedSnapshot(Path trustedRoot, Path path, long expectedSize, String sha256)
            throws IOException {
        if (expectedSize < 0 || sha256 == null || !sha256.matches("[a-fA-F0-9]{64}")) {
            throw secureReadFailure();
        }
        // The channel is created exclusively, owner-only, and unlinked on open on the supported Unix platforms.
        Path temporary = Path.of(System.getProperty("java.io.tmpdir"), "hg-download-" + UUID.randomUUID());
        var mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        var options = java.util.Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
        FileChannel copy = FileChannel.open(temporary, options, mode);
        try {
            var checksum = readSecurely(trustedRoot, path, descriptor -> copyVerified(descriptor, copy, expectedSize));
            if (copy.size() != expectedSize || !checksum.equalsIgnoreCase(sha256)) {
                throw new FileVersionMismatchException();
            }
            return Channels.newInputStream(copy.position(0));
        } catch (IOException | RuntimeException | Error failure) {
            try {
                copy.close();
            } catch (IOException closing) {
                failure.addSuppressed(closing);
            }
            throw failure;
        }
    }

    private <T> T readSecurely(Path trustedRoot, Path path, NativeFileReader<T> reader) throws IOException {
        Path normalizedRoot = trustedRoot.toAbsolutePath().normalize();
        Path normalizedPath = path.toAbsolutePath().normalize();
        if (!normalizedPath.startsWith(normalizedRoot)) {
            throw new IOException("Path escapes trusted root");
        }
        Path relative = normalizedRoot.relativize(normalizedPath);
        if (relative.getNameCount() == 0 || relative.startsWith("..")) {
            throw new IOException("Path escapes trusted root");
        }
        return readFileSecurelyNative(normalizedRoot, relative, reader);
    }

    private <T> T readFileSecurelyNative(Path trustedRoot, Path relative, NativeFileReader<T> reader)
            throws IOException {
        NativeOpenFlags flags = nativeOpenFlags();
        List<Integer> descriptors = new java.util.ArrayList<>();
        try {
            int directoryFd = openNative(trustedRoot.toString(), flags.directoryFlags());
            descriptors.add(directoryFd);
            for (int index = 0; index < relative.getNameCount() - 1; index++) {
                directoryFd = openAtNative(
                        directoryFd,
                        relative.getName(index).toString(),
                        flags.directoryFlags()
                );
                descriptors.add(directoryFd);
            }
            int fileFd = openAtNative(
                    directoryFd,
                    relative.getFileName().toString(),
                    flags.fileFlags()
            );
            descriptors.add(fileFd);
            requireRegularFile(fileFd, flags);
            return reader.read(fileFd);
        } finally {
            for (int index = descriptors.size() - 1; index >= 0; index--) {
                LibC.INSTANCE.close(descriptors.get(index));
            }
        }
    }

    private void requireRegularFile(int descriptor, NativeOpenFlags flags) throws IOException {
        try (Memory fileStatus = new Memory(flags.statBufferBytes())) {
            while (true) {
                int result = LibC.INSTANCE.fstat(descriptor, fileStatus);
                if (result == 0) {
                    break;
                }
                if (Native.getLastError() != EINTR) {
                    throw secureReadFailure();
                }
            }
            long mode = flags.statModeWidth() == Integer.BYTES
                    ? Integer.toUnsignedLong(fileStatus.getInt(flags.statModeOffset()))
                    : Short.toUnsignedLong(fileStatus.getShort(flags.statModeOffset()));
            if ((mode & FILE_TYPE_MASK) != REGULAR_FILE_TYPE) {
                throw secureReadFailure();
            }
        }
    }

    private int openNative(String path, int flags) throws IOException {
        while (true) {
            int descriptor = LibC.INSTANCE.open(path, flags);
            if (descriptor >= 0) {
                return descriptor;
            }
            if (Native.getLastError() != EINTR) {
                throw secureReadFailure();
            }
        }
    }

    private int openAtNative(int parentDescriptor, String name, int flags) throws IOException {
        while (true) {
            int descriptor = LibC.INSTANCE.openat(parentDescriptor, name, flags);
            if (descriptor >= 0) {
                return descriptor;
            }
            int error = Native.getLastError();
            if (error == ENOENT) {
                throw new NoSuchFileException(name);
            }
            if (error != EINTR) {
                throw secureReadFailure();
            }
        }
    }

    private String checksumNative(int descriptor) throws IOException {
        return copyVerified(descriptor, null, Long.MAX_VALUE);
    }

    private String copyVerified(int descriptor, FileChannel copy, long expectedSize) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
        byte[] buffer = new byte[64 * 1024];
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Read cancelled");
            }
            long read = LibC.INSTANCE.read(descriptor, buffer, buffer.length);
            if (read == 0) {
                return HexFormat.of().formatHex(digest.digest());
            }
            if (read > 0) {
                int count = Math.toIntExact(read);
                if (copy != null) {
                    if (count > expectedSize - copy.position()) throw new FileVersionMismatchException();
                    var bytes = ByteBuffer.wrap(buffer, 0, count);
                    while (bytes.hasRemaining()) copy.write(bytes);
                }
                digest.update(buffer, 0, count);
            } else if (Native.getLastError() != EINTR) {
                throw secureReadFailure();
            }
        }
    }

    @FunctionalInterface
    private interface NativeFileReader<T> {
        T read(int descriptor) throws IOException;
    }

    private SecureReadResult readNative(int descriptor, long maxBytes) throws IOException {
        int limit = (int) Math.min(Math.max(maxBytes, 0L), Integer.MAX_VALUE - 1L);
        int remaining = limit + 1;
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(remaining, READ_CHUNK_BYTES));
        byte[] buffer = new byte[Math.min(remaining, READ_CHUNK_BYTES)];
        while (remaining > 0) {
            int requested = Math.min(buffer.length, remaining);
            long read = LibC.INSTANCE.read(descriptor, buffer, requested);
            if (read == 0L) {
                break;
            }
            if (read < 0L) {
                if (Native.getLastError() == EINTR) {
                    continue;
                }
                throw secureReadFailure();
            }
            int bytesRead = Math.toIntExact(read);
            output.write(buffer, 0, bytesRead);
            remaining -= bytesRead;
        }
        byte[] readBytes = output.toByteArray();
        return new SecureReadResult(
                readBytes.length,
                readBytes.length > limit ? new byte[0] : readBytes
        );
    }

    private NativeOpenFlags nativeOpenFlags() throws SecureFileAccessUnavailableException {
        if (Platform.isMac()) {
            return new NativeOpenFlags(
                    0x0000 | 0x00000004 | 0x00000100 | 0x01000000,
                    0x0000 | 0x00000100 | 0x00100000 | 0x01000000,
                    4L,
                    Short.BYTES,
                    512L
            );
        }
        if (Platform.isLinux() && Platform.isARM() && Platform.is64Bit()) {
            // Linux AArch64 uses different O_NOFOLLOW/O_DIRECTORY values from x86-64.
            return new NativeOpenFlags(
                    0x0000 | 0x00000800 | 0x00008000 | 0x00080000,
                    0x0000 | 0x00008000 | 0x00004000 | 0x00080000,
                    16L,
                    Integer.BYTES,
                    512L
            );
        }
        if (Platform.isLinux() && Platform.isIntel() && Platform.is64Bit()) {
            return new NativeOpenFlags(
                    0x0000 | 0x00000800 | 0x00020000 | 0x00080000,
                    0x0000 | 0x00020000 | 0x00010000 | 0x00080000,
                    24L,
                    Integer.BYTES,
                    512L
            );
        }
        throw new SecureFileAccessUnavailableException();
    }

    private IOException secureReadFailure() {
        return new IOException("Secure file access failed");
    }

    private interface LibC extends Library {
        LibC INSTANCE = Native.load(Platform.C_LIBRARY_NAME, LibC.class);

        int open(String path, int flags);

        int openat(int directoryDescriptor, String path, int flags);

        int fstat(int descriptor, Memory fileStatus);

        long read(int descriptor, byte[] buffer, long count);

        int close(int descriptor);
    }

    private record NativeOpenFlags(
            int fileFlags,
            int directoryFlags,
            long statModeOffset,
            int statModeWidth,
            long statBufferBytes
    ) {}
}

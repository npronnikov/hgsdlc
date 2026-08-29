package ru.hgd.sdlc.adapters.plugin.shared;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
public class DefaultWorkspaceAdapter implements WorkspacePort {
    private static final int EINTR = 4;
    private static final int READ_CHUNK_BYTES = 8192;

    @Override
    public boolean exists(Path path) {
        return path != null && Files.exists(path);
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
        Path normalizedRoot = trustedRoot.toAbsolutePath().normalize();
        Path normalizedPath = path.toAbsolutePath().normalize();
        if (!normalizedPath.startsWith(normalizedRoot)) {
            throw new IOException("Path escapes trusted root");
        }
        Path relative = normalizedRoot.relativize(normalizedPath);
        if (relative.getNameCount() == 0 || relative.startsWith("..")) {
            throw new IOException("Path escapes trusted root");
        }
        try (DirectoryStream<Path> rootStream = Files.newDirectoryStream(normalizedRoot)) {
            if (rootStream instanceof SecureDirectoryStream<?>) {
                @SuppressWarnings("unchecked")
                SecureDirectoryStream<Path> secureRoot = (SecureDirectoryStream<Path>) rootStream;
                return readFileSecurely(secureRoot, relative, 0, maxBytes);
            }
        }
        return readFileSecurelyNative(normalizedRoot, relative, maxBytes);
    }

    private SecureReadResult readFileSecurely(
            SecureDirectoryStream<Path> directory,
            Path relative,
            int segmentIndex,
            long maxBytes
    ) throws IOException {
        Path segment = relative.getName(segmentIndex);
        if (segmentIndex < relative.getNameCount() - 1) {
            try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(
                    segment,
                    LinkOption.NOFOLLOW_LINKS
            )) {
                return readFileSecurely(child, relative, segmentIndex + 1, maxBytes);
            }
        }
        try (SeekableByteChannel channel = directory.newByteChannel(
                segment,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
        )) {
            long size = channel.size();
            long contentLimit = Math.min(Math.max(maxBytes, 0L), Integer.MAX_VALUE);
            byte[] content = size > contentLimit ? new byte[0] : readContent(channel, (int) size);
            return new SecureReadResult(size, content);
        }
    }

    private byte[] readContent(SeekableByteChannel channel, int size) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(size);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer);
            if (read <= 0) {
                break;
            }
        }
        return Arrays.copyOf(buffer.array(), buffer.position());
    }

    private SecureReadResult readFileSecurelyNative(Path trustedRoot, Path relative, long maxBytes) throws IOException {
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
            return readNative(fileFd, maxBytes);
        } finally {
            for (int index = descriptors.size() - 1; index >= 0; index--) {
                LibC.INSTANCE.close(descriptors.get(index));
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
            if (Native.getLastError() != EINTR) {
                throw secureReadFailure();
            }
        }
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
                    0x0000 | 0x00000100 | 0x01000000,
                    0x0000 | 0x00000100 | 0x00100000 | 0x01000000
            );
        }
        if (Platform.isLinux()) {
            return new NativeOpenFlags(
                    0x0000 | 0x00020000 | 0x00080000,
                    0x0000 | 0x00020000 | 0x00010000 | 0x00080000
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

        long read(int descriptor, byte[] buffer, long count);

        int close(int descriptor);
    }

    private record NativeOpenFlags(
            int fileFlags,
            int directoryFlags
    ) {}
}

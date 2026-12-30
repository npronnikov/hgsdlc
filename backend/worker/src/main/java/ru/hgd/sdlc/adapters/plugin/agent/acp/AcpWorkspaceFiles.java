package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Platform;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Pin every component after resolution, including the workspace itself.
 * macOS lacks SecureDirectoryStream and Java has no descriptor-relative mkdir.
 */
final class AcpWorkspaceFiles {
    private AcpWorkspaceFiles() {}

    static List<String> read(Path path) throws IOException {
        int fd = open(path, null);
        try {
            var bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (true) {
                long count = Posix.INSTANCE.read(fd, buffer, buffer.length);
                if (count < 0) throw new IOException("ACP read failed");
                if (count == 0) return bytes.toString(StandardCharsets.UTF_8).lines().toList();
                bytes.write(buffer, 0, (int) count);
            }
        } finally {
            Posix.INSTANCE.close(fd);
        }
    }

    static void write(Path workspace, Path path, String content) throws IOException {
        int fd = open(path, workspace);
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (var memory = new com.sun.jna.Memory(bytes.length + 1L)) {
                memory.write(0, bytes, 0, bytes.length);
                long position = 0;
                while (position < bytes.length) {
                    long count = Posix.INSTANCE.write(fd, memory.share(position), bytes.length - position);
                    if (count <= 0) throw new IOException("ACP write failed");
                    position += count;
                }
            }
        } finally {
            Posix.INSTANCE.close(fd);
        }
    }

    private static int open(Path path, Path writableRoot) throws IOException {
        int flags = directoryFlags();
        int descriptor = Posix.INSTANCE.open("/", flags);
        if (descriptor < 0) throw new IOException("Cannot open filesystem root");
        try {
            Path current = path.getRoot();
            for (Path name : path.getParent()) {
                current = current.resolve(name);
                int child = Posix.INSTANCE.openat(descriptor, name.toString(), flags, 0);
                if (child < 0 && Native.getLastError() == 2 && writableRoot != null
                        && current.startsWith(writableRoot) && !current.equals(writableRoot)) {
                    // A concurrent mkdir is harmless. Validate the entry by opening it again.
                    Posix.INSTANCE.mkdirat(descriptor, name.toString(), 0700);
                    child = Posix.INSTANCE.openat(descriptor, name.toString(), flags, 0);
                }
                if (child < 0) throw new IOException("Cannot open ACP parent directory");
                Posix.INSTANCE.close(descriptor);
                descriptor = child;
            }
            // O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, plus O_WRONLY | O_CREAT | O_TRUNC for writes.
            int fileFlags = Platform.isMac() ? 0x100 | 0x01000000 | 4
                    : (Platform.isARM() ? 0x8000 : 0x20000) | 0x80000 | 0x800;
            if (writableRoot != null) fileFlags |= Platform.isMac() ? 0x601 : 0x241;
            int fd = Posix.INSTANCE.openat(descriptor, path.getFileName().toString(), fileFlags, 0600);
            if (fd < 0) throw new IOException("Cannot open ACP file");
            return fd;
        } finally {
            Posix.INSTANCE.close(descriptor);
        }
    }

    // O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC, matching DefaultWorkspaceAdapter.
    private static int directoryFlags() throws IOException {
        if (Platform.isMac()) return 0x00100000 | 0x00000100 | 0x01000000;
        if (Platform.isLinux() && Platform.is64Bit()) {
            if (Platform.isARM()) return 0x4000 | 0x8000 | 0x80000;
            if (Platform.isIntel()) return 0x10000 | 0x20000 | 0x80000;
        }
        throw new IOException("Secure ACP directory creation unavailable");
    }

    private interface Posix extends Library {
        Posix INSTANCE = Native.load(Platform.C_LIBRARY_NAME, Posix.class);

        int open(String path, int flags);
        int openat(int parent, String name, int flags, Object... mode);
        long read(int descriptor, byte[] buffer, long length);
        long write(int descriptor, com.sun.jna.Pointer buffer, long length);
        int mkdirat(int parent, String name, int mode);
        int close(int descriptor);
    }
}

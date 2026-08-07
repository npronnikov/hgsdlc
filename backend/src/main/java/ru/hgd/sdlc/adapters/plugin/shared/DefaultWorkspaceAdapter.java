package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
public class DefaultWorkspaceAdapter implements WorkspacePort {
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
}

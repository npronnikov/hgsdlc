package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class WorkspaceFs {
    // Keep checksum memory bounded even when run-scope artifacts are large.
    private static final int CHECKSUM_CHUNK_BYTES = 65_536;

    private final WorkspacePort workspacePort;

    public WorkspaceFs(WorkspacePort workspacePort) {
        this.workspacePort = workspacePort;
    }

    public boolean exists(Path path) {
        return workspacePort.exists(path);
    }

    public String fileChecksumOrNull(Path path) {
        if (!workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long offset = 0L;
            while (true) {
                WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(path, offset, CHECKSUM_CHUNK_BYTES);
                if (chunk.bytesRead() <= 0) {
                    break;
                }
                digest.update(chunk.data(), 0, chunk.bytesRead());
                offset = chunk.normalizedOffset() + chunk.bytesRead();
                if (offset >= chunk.fileLength()) {
                    break;
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file checksum: " + path);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    public long fileSize(Path path) {
        try {
            return workspacePort.exists(path) ? workspacePort.size(path) : 0L;
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file size: " + path);
        }
    }

    public void writeFile(Path path, byte[] bytes) {
        createDirectories(path.getParent());
        try {
            workspacePort.write(path, bytes);
        } catch (IOException ex) {
            throw new ValidationException("Failed to write file: " + path);
        }
    }

    public void createDirectories(Path path) {
        try {
            workspacePort.createDirectories(path);
        } catch (IOException ex) {
            throw new ValidationException("Failed to create directories: " + path);
        }
    }

    public String readFileContent(Path path) {
        try {
            byte[] bytes = workspacePort.readAllBytes(path);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file: " + path);
        }
    }
}

package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

@Component
public class WorkspaceFs {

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
            return ChecksumUtil.sha256(new String(workspacePort.readAllBytes(path), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file checksum: " + path);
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

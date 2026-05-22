package ru.hgd.sdlc.application.shared.port.out;

import java.nio.file.Path;

public interface DiskSpacePort {
    DiskSpace of(Path root);

    record DiskSpace(long usableBytes, long totalBytes) {}
}

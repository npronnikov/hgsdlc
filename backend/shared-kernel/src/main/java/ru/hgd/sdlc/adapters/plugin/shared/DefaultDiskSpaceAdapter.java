package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class DefaultDiskSpaceAdapter implements DiskSpacePort {
    @Override
    public DiskSpace of(Path root) {
        // workspace_root может ещё не существовать (fresh install) — берём volume ближайшего существующего предка
        Path path = toRealIfExists(root.toAbsolutePath().normalize());
        while (path != null) {
            try {
                var store = Files.getFileStore(path);
                return new DiskSpace(store.getUsableSpace(), store.getTotalSpace());
            } catch (IOException ex) {
                // существующий, но нечитаемый путь — инфраструктурный сбой: подъём к предку
                // молча подсунет volume другого тома
                if (Files.exists(path)) {
                    throw new IllegalStateException("Failed to read disk space: " + path, ex);
                }
                path = path.getParent();
            }
        }
        throw new IllegalStateException("Failed to read disk space: " + root);
    }

    private Path toRealIfExists(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException ex) {
            return path;
        }
    }
}

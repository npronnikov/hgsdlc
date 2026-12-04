package ru.hgd.sdlc.worker.application.port.out;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort.RepositorySource;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.domain.LabRunEntity;

public interface RunWorkspacePort {
    @FunctionalInterface
    interface CancellationCheck {
        void check() throws InterruptedException;
    }

    Path path(LabRunEntity run);

    Map<String, String> prepare(LabRunEntity run, List<RepositorySource> sources, CancellationCheck cancellation)
            throws IOException, InterruptedException;

    void writeInput(LabRunEntity run, UUID gateId, byte[] bytes, String digest) throws IOException;

    FileView read(LabRunEntity run, String path) throws IOException;
}

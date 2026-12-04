package ru.hgd.sdlc.worker.application.port.out;

import java.util.UUID;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;

public interface WorkerRoutingPort {
    void wake(UUID runId, Binding owner);

    FileView read(UUID runId, Binding owner, String path);
}
